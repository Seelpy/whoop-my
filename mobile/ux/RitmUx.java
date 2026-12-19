package local.wearable.tracker;

import android.app.*;
import android.bluetooth.*;
import android.health.connect.datatypes.*;
import static android.health.connect.datatypes.SleepSessionRecord.StageType.*;
import android.graphics.*;
import android.os.Looper;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.util.*;
import java.time.*;
import org.robolectric.shadows.ShadowDialog;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;
import org.robolectric.android.controller.ActivityController;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35, manifest=Config.NONE, qualifiers="ru-rRU-w393dp-h852dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class RitmUx {
    RitmActivity app;
    ActivityController<RitmActivity> controller;
    @After public void close(){controller.pause().stop().destroy();}
    View root;
    @Before public void setup() throws Exception {
        // Each Robolectric method owns a new Application and BluetoothManager.
        var shared = Strap.class.getDeclaredField("shared");
        shared.setAccessible(true);
        shared.set(null,null);
        if (RuntimeEnvironment.getQualifiers().contains("w320dp")) RuntimeEnvironment.setFontScale(1.35f);
        controller = Robolectric.buildActivity(RitmActivity.class);
        app = controller.get();
        app.setTheme(android.R.style.Theme_Material_NoActionBar);
        controller.setup();
        root = app.getWindow().getDecorView();
    }
    List<TextView> labels(View node) {
        List<TextView> result = new ArrayList<>();
        if (node instanceof TextView text) result.add(text);
        if (node instanceof ViewGroup group)
            for(int i=0;i<group.getChildCount();i++) result.addAll(labels(group.getChildAt(i)));
        return result;
    }
    View find(String title) {
        return labels(root).stream().filter(t -> t.getText().toString().equals(title) && t.isShown())
            .findFirst().orElseThrow(() -> new AssertionError(title));
    }
    void panel(String name){
        var dialog=ShadowDialog.getLatestDialog();
        assertTrue(dialog.isShowing());
        labels(dialog.getWindow().getDecorView()).stream().filter(v->v.getText().toString().equals(name)).findFirst().orElseThrow().performClick();
        shadowOf(Looper.getMainLooper()).idle();
    }
    void quick(String name){tap("＋   Записать событие");panel(name);}
    void tap(String title) {
        View target = find(title);
        if(Set.of("Сегодня","История","Неделя").contains(title)){
            target=labels(root).stream().filter(t->title.equals(t.getText().toString())&&t.isShown()&&t.getParent() instanceof View v&&title.equals(v.getContentDescription())).findFirst().orElseThrow();
        }
        while (!target.isClickable()) target = (View)target.getParent();
        assertTrue(target.performClick());
        shadowOf(Looper.getMainLooper()).idle();
    }
    void capture(String id) throws Exception {
        shadowOf(Looper.getMainLooper()).idle();
        int w = root.getWidth(), h = root.getHeight();
        assertTrue(w > 0 && h > 0);
        Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        root.draw(new Canvas(bmp));
        try(FileOutputStream file = new FileOutputStream(System.getProperty("shots")+"/"+id+".png")){
            bmp.compress(Bitmap.CompressFormat.PNG,100,file);
        }
        for (TextView text:labels(root)) {
            if(text.isShown() && text.isClickable() && text.getHeight()>0)
                assertTrue(text.getText()+" tap size "+text.getHeight(),text.getHeight()>=48*app.getResources().getDisplayMetrics().density-1);
        }
    }
    @Test public void home() throws Exception { capture("home"); }
    @Test public void morning() throws Exception {
        tap("Утро");
        capture("morning");
        assertFalse(has("0 из 0"));
        assertTrue(find("Отметить пробуждение").getTop() < find("Намерение на день").getTop());
    }
    @Test public void sleep() throws Exception { tap("Сон"); capture("sleep"); }
    @Test public void more() throws Exception { tap("Сегодня");tap("Настройки"); capture("more"); }

    boolean has(String value){
        return labels(root).stream().anyMatch(t -> t.getText().toString().contains(value));
    }
    void saveDialog(){
        AlertDialog dialog = (AlertDialog)ShadowDialog.getLatestDialog();
        assertTrue(dialog.isShowing());
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        assertFalse(dialog.isShowing());
    }
    @Test public void alreadyConnectedWithoutAdvertisement() throws Exception {
        shadowOf(app.getApplication()).grantPermissions("android.permission.BLUETOOTH_SCAN","android.permission.BLUETOOTH_CONNECT");
        BluetoothManager manager = app.getApplication().getSystemService(BluetoothManager.class);
        BluetoothAdapter adapter = manager.getAdapter();
        shadowOf(adapter).setState(BluetoothAdapter.STATE_ON);
        shadowOf(adapter).setEnabled(true);
        BluetoothDevice strap = adapter.getRemoteDevice("02:00:00:00:00:11");
        shadowOf(strap).setName("WHOOP 4.0");
        shadowOf(manager).addDevice(BluetoothProfile.GATT, BluetoothProfile.STATE_CONNECTED,strap);
        shadowOf(adapter).setBondedDevices(Set.of(strap));
        tap("Подключить WHOOP");
        capture("connected");
        assertTrue(has("Уже подключено к Samsung"));
        assertEquals(1,labels(root).stream().filter(t -> t.getText().toString().equals("WHOOP 4.0")).count());
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(13));
        assertTrue(has("Выберите браслет"));
        assertTrue(has("Уже подключено к Samsung"));
    }
    @Test public void startPairingAndReturn() throws Exception {
        tap("Подключить WHOOP");
        capture("device");
        assertTrue(has("Найти браслет"));
        app.onBackPressed();
        assertTrue(has("События дня"));
    }
    @Test public void morningPersistsAndCanBeEdited() throws Exception {
        tap("Утро");tap("Отметить пробуждение");
        saveDialog();
        assertTrue(has("Изменить отметку"));
        tap("Изменить отметку");
        saveDialog();
        try(LocalHistory db = new LocalHistory(app)){
            assertEquals(1,db.list("morning", 10).size());
        }
    }
    @Test public void recordSleepAndSeeHistory() throws Exception {
        tap("Сон");
        tap("Записать сон");
        saveDialog();
        assertTrue(has("История сна"));
        try(LocalHistory db = new LocalHistory(app)){
            Entry night = db.list("sleep",1).get(0);
            assertEquals("480",night.getFields().get("Asleep duration (min)"));
            assertEquals(night.getStart().toLocalDate().plusDays(1),night.getEnd().toLocalDate());
        }
        tap("Сегодня");
        if(LocalTime.now().getHour()>=5) assertTrue(has("8 ч"));
    }
    @Test public void phraseWithNoMic() throws Exception {
        tap("Утро");
        tap("Режим и мантры");tap("Добавить мантры");
        Dialog dialog = ShadowDialog.getLatestDialog();
        EditText phrases = (EditText)labels(dialog.getWindow().getDecorView()).stream()
            .filter(v -> v instanceof EditText).findFirst().get();
        phrases.setText("Я выбираю цель\nЯ начинаю день");
        saveDialog();
        app.onBackPressed();tap("Читать мантры");
        assertTrue(has("Я выбираю цель"));
        tap("Отметить вручную");
        assertTrue(has("Я начинаю день"));
        tap("Отметить вручную");
        assertTrue(has("Ритуал завершён"));
        tap("К утру");
        assertTrue(has("Последнее чтение"));
    }
    @Test public void weekWithGaps() throws Exception {
        try(LocalHistory db = new LocalHistory(app)){
            for(int i=0;i<7;i++){
                if(i==2) continue;
                LocalDateTime end = LocalDate.now().minusDays(i).atTime(5,0);
                int minutes = 450 + (i*37)%85;
                db.save(List.of(new Entry("sleep","example"+i,end.minusMinutes(minutes),end,"false",
                    Map.of("Asleep duration (min)",String.valueOf(minutes),"source","manual"))));
            }
        }
        tap("Сон");
        capture("week");
        assertTrue(has("Сон за 7 дней"));
        tap("Неделя");tap("Тренды");
        capture("trend");
    }
    @Test public void healthAndBack() throws Exception {
        tap("Сон");
        tap("Сон из Health Connect");
        assertTrue(has("Выбрать разрешения"));
        app.onBackPressed();
        assertTrue(has("Записать сон"));
    }
    @Test public void activityBackToOrigin() throws Exception {
        tap("Активность");
        app.onBackPressed();
        assertTrue(has("События дня"));
        tap("Неделя");
        tap("Движение");
        app.onBackPressed();
        assertTrue(has("План недели"));
    }
    @Test public void workoutsAndStrength() throws Exception {
        tap("Активность");
        capture("activity");
        tap("Записать силовую");
        Dialog dialog = ShadowDialog.getLatestDialog();
        List<EditText> fields = labels(dialog.getWindow().getDecorView()).stream()
            .filter(t -> t instanceof EditText).map(t -> (EditText)t).toList();
        fields.get(1).setText("20");
        fields.get(2).setText("Приседание");
        fields.get(3).setText("10");
        fields.get(4).setText("50");
        saveDialog();
        assertTrue(has("500 кг"));
        assertTrue(has("Повторить тренировку"));
    }
    @Test @Config(qualifiers="ru-rRU-w320dp-h640dp-xhdpi")
    public void largeFont() throws Exception {
        assertEquals(1.35f,app.getResources().getConfiguration().fontScale,0.01f);
        capture("small");
        assertEquals(1,((TextView)find("Восстановление")).getLineCount());
        tap("Утро");
        capture("small_morning");tap("Сегодня");
        tap("Сон");
        capture("small_sleep");
    }
    @Test public void workoutPauseAndSave() throws Exception {
        ActivityController<WorkoutActivity> workout = Robolectric.buildActivity(WorkoutActivity.class);
        workout.get().setTheme(android.R.style.Theme_Material_NoActionBar);
        workout.setup();
        root = workout.get().getWindow().getDecorView();
        try {
            tap("Начать");
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(4));
            tap("Пауза");
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(10));
            tap("Продолжить");
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2));
            capture("workout");
            tap("Сохранить тренировку");
            try(LocalHistory db = new LocalHistory(app)){
                Entry record = db.list("workout",1).get(0);
                assertEquals("6",record.getFields().get("Duration (sec)"));
                assertFalse(record.getFields().containsKey("Average HR (bpm)"));
            }
        } finally { workout.pause().stop().destroy(); }
    }
    @Test public void actualSleepRequiresFullCoverage(){
        Instant end = Instant.parse("2026-12-17T05:00:00Z");
        Instant start = end.minusSeconds(28800);
        Metadata meta = new Metadata.Builder().setId("synthetic")
            .setDataOrigin(new DataOrigin.Builder().setPackageName("local.test").build()).build();
        SleepSessionRecord.Stage awake = new SleepSessionRecord.Stage(start,start.plusSeconds(600),STAGE_TYPE_AWAKE);
        SleepSessionRecord.Stage rest = new SleepSessionRecord.Stage(start.plusSeconds(600),end,STAGE_TYPE_SLEEPING_LIGHT);
        SleepSessionRecord.Builder record = new SleepSessionRecord.Builder(meta,start,end);
        Entry complete = HealthReaderKt.convertSleep(record.setStages(List.of(awake,rest)).build(),end);
        assertEquals("470",complete.getFields().get("Asleep duration (min)"));
        assertEquals("10",complete.getFields().get("Awake duration (min)"));
        Entry missing = HealthReaderKt.convertSleep(record.setStages(List.of(rest)).build(),end);
        assertNull(missing.getFields().get("Asleep duration (min)"));
        assertEquals("480",missing.getFields().get("elapsed"));
    }
    @Test public void changingPlanRecalculatesBedtime(){
        tap("Утро");
        tap("Режим и мантры");tap("Изменить план сна");
        Dialog dialog = ShadowDialog.getLatestDialog();
        EditText hours = (EditText)labels(dialog.getWindow().getDecorView()).stream()
            .filter(v -> v instanceof EditText).findFirst().get();
        hours.setText("7");
        saveDialog();
        assertTrue(has("в кровать в 21:45"));
    }
    @Test public void restoreRoundtrip() throws Exception {
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        char[] pass = "synthetic-pass".toCharArray();
        LocalDateTime now = LocalDateTime.now();
        Entry record = new Entry("pulse","example",now,now,"",Map.of("avg","72"));
        Backup.INSTANCE.write(data,pass,List.of(record));
        assertEquals(List.of(record),Backup.INSTANCE.read(new ByteArrayInputStream(data.toByteArray()),pass));
    }
}
