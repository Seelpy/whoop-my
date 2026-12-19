package local.wearable.tracker;

import android.app.*;
import local.wearable.tracker.diagnostic.*;
import org.robolectric.Robolectric;
import android.bluetooth.*;
import android.content.*;
import android.health.connect.datatypes.*;
import android.os.*;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.time.*;
import java.util.*;
import org.junit.*;
import org.robolectric.annotation.*;
import org.robolectric.shadows.*;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;
import static android.health.connect.datatypes.SleepSessionRecord.StageType.*;

/** Extended acceptance suite for the shipped build. Inherits all baseline scenarios. */
@Config(sdk=35,manifest=Config.NONE,qualifiers="ru-rRU-w393dp-h852dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class RitmAudit extends RitmUx {
    AlertDialog modal(){return (AlertDialog)ShadowDialog.getLatestDialog();}
    List<TextView> controls(){return labels(modal().getWindow().getDecorView());}
    List<EditText> inputs(){return controls().stream().filter(v->v instanceof EditText).map(v->(EditText)v).toList();}
    void press(int id){modal().getButton(id).performClick(); idle();}
    void idle(){shadowOf(Looper.getMainLooper()).idle();}
    void inside(String label){controls().stream().filter(t->t.getText().toString().equals(label)).findFirst().orElseThrow().performClick(); idle();}
    boolean dialogHas(String s){return controls().stream().anyMatch(t->t.getText().toString().contains(s));}
    void waitSec(int n){shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(n));}
    void insert(Entry... entries){try(LocalHistory db=new LocalHistory(app)){db.save(Arrays.asList(entries));}}
    List<Entry> all(String kind){try(LocalHistory db=new LocalHistory(app)){return db.list(kind,1000);}}
    Entry night(int ago,int minutes){
        LocalDateTime end=LocalDate.now().minusDays(ago).atTime(5,0);
        return new Entry("sleep","ex/"+ago,end.minusMinutes(minutes),end,"false",Map.of("source","manual","Asleep duration (min)",""+minutes));
    }
    void bt(){
        shadowOf(app.getApplication()).grantPermissions("android.permission.BLUETOOTH_SCAN","android.permission.BLUETOOTH_CONNECT");
        BluetoothAdapter adapter=app.getApplication().getSystemService(BluetoothManager.class).getAdapter();
        shadowOf(adapter).setState(BluetoothAdapter.STATE_ON);
        shadowOf(adapter).setEnabled(true);
    }
    @Test public void noDataNoFakeScores(){
        assertFalse(has("CSV")||has("sleeps.csv")||has("ZIP")||has("%"));
        tap("Восстановление");
        assertTrue(has("Пока нет записей"));
        assertFalse(has("WHOOP · 0%"));
        tap("Сегодня");tap("Настройки");
        assertTrue(has("3.2.0"));
        assertFalse(has("Сравнить недели")||has("Тренды"));
    }
    @Test public void nearbyDeniedAndContinue(){
        tap("Подключить WHOOP");
        app.onRequestPermissionsResult(41,new String[]{"android.permission.BLUETOOTH_SCAN"},new int[]{-1});
        assertTrue(dialogHas("Нужен доступ к Bluetooth"));
        press(-2);
        app.onBackPressed();
        tap("Сон");
        assertTrue(has("Записать сон"));
    }
    @Test public void noDevicesTimeoutAndRetry(){
        bt();
        tap("Подключить WHOOP");
        assertTrue(has("Идёт поиск"));
        waitSec(13);
        assertTrue(has("WHOOP не найден"));
        tap("Найти браслет");
        tap("Остановить поиск");
        assertFalse(has("Идёт поиск"));
    }
    @Test public void bondedOnly(){
        bt();
        BluetoothAdapter adapter=app.getApplication().getSystemService(BluetoothManager.class).getAdapter();
        BluetoothDevice band=adapter.getRemoteDevice("02:00:00:00:00:22");
        shadowOf(band).setName("whoop-test");
        shadowOf(adapter).setBondedDevices(Set.of(band));
        tap("Подключить WHOOP");
        assertTrue(has("Сопряжено с Samsung") && has("whoop-test"));
        tap("whoop-test");
        waitSec(21);
        assertFalse(has("Устанавливаем связь"));
    }
    @Test public void oneUnnamedGattCandidate(){
        bt();
        BluetoothManager manager=app.getApplication().getSystemService(BluetoothManager.class);
        BluetoothDevice band=manager.getAdapter().getRemoteDevice("02:00:00:00:00:33");
        shadowOf(manager).addDevice(BluetoothProfile.GATT,BluetoothProfile.STATE_CONNECTED,band);
        tap("Подключить WHOOP");
        assertTrue(has("Уже подключено к Samsung"));
        assertTrue(has("00:33"));
    }
    @Test public void bluetoothOffAndCancel(){
        tap("Подключить WHOOP");
        app.onActivityResult(42,Activity.RESULT_CANCELED,null);
        assertTrue(has("Bluetooth выключен") && has("Повторить поиск"));
    }
    @Test public void repeatedSleepAndNoDuplicates(){
        tap("Сон");tap("Записать сон");saveDialog();
        tap("Записать сон");saveDialog();
        assertEquals(1,all("sleep").size());
    }
    @Test public void sleepInvalidAndCancel(){
        tap("Сон");tap("Записать сон");
        inputs().get(0).setText("480");
        press(-1);
        assertTrue(modal().isShowing());
        press(-2);
        assertTrue(all("sleep").isEmpty());
    }
    @Test public void napDoesNotEnterNight(){
        tap("Сон");tap("Записать сон");inside("Дневной сон");saveDialog();
        assertTrue(has("Дневной сон ·"));
        assertTrue(has("План на ночь"));
        assertFalse(has("Сон за 7 дней"));
    }
    @Test public void nightEditAndDelete(){
        insert(night(1,480));
        tap("Сон");
        String label=labels(root).stream().map(t->t.getText().toString()).filter(t->t.startsWith("Сон · ")).findFirst().orElseThrow();
        tap(label);press(-1);
        inputs().get(0).setText("55");saveDialog();
        assertTrue(has("7 ч 5 мин"));assertEquals(1,all("sleep").size());
        tap(label);press(-3);press(-2);assertEquals(1,all("sleep").size());
        tap(label);press(-3);press(-1);assertTrue(all("sleep").isEmpty());
    }
    @Test public void newNapMustNotOverwriteNightWithoutConsent(){
        tap("Сон");tap("Записать сон");saveDialog();
        tap("Записать сон");inside("Дневной сон");press(-1);
        assertTrue(modal().isShowing() && dialogHas("Уже есть сон"));
        press(-2);
        assertTrue("New nap silently replaced existing main night", all("sleep").stream().anyMatch(e->e.getLabel().equals("false")));
    }
    @Test public void wakeHistoryTwoOfFive(){
        String[] cases={"SELF","SELF","SELF","ALARM","OTHER","UNKNOWN",null};
        for(int i=0;i<7;i++){
            if(cases[i]==null)continue;
            LocalDate d=LocalDate.now().minusDays(6-i);
            LocalDateTime t=d.atTime(i==2?4:5,i==2?40:0);
            insert(new Entry("morning",d.toString(),t,t,"",Map.of("cause",cases[i],"target","05:00","radius","15","external","false","reservePlanned",""+(i==1))));
        }
        tap("Утро");
        assertTrue(has("2 из 5") && has("Без подтверждения · 2") && has("До резерва · 1") && has("Без будильника · 1"));
    }
    @Test public void morningAlertAndInvalidScore(){
        tap("Утро");tap("Отметить пробуждение");inputs().get(1).setText("6");press(-1);
        assertTrue(all("morning").isEmpty());inputs().get(1).setText("4");saveDialog();
        tap("Я взбодрился");
        assertTrue(has("взбодрился через"));assertFalse(has("Я взбодрился"));
        assertEquals("4",all("morning").get(0).getFields().get("alertness"));
    }
    @Test public void planEditDoesNotChangePast(){
        tap("Утро");tap("Отметить пробуждение");saveDialog();
        tap("Режим и мантры");tap("Изменить план сна");inputs().get(3).setText("42");saveDialog();app.onBackPressed();
        tap("Изменить отметку");saveDialog();
        assertEquals("15",all("morning").get(0).getFields().get("radius"));
        assertEquals("42",all("settings").get(0).getFields().get("radius"));
    }
    @Test public void zeroSleepGoalRejected(){
        tap("Настройки");tap("Режим и мантры");tap("Изменить план сна");inputs().get(0).setText("0");press(-1);
        assertTrue(modal().isShowing());assertTrue(all("settings").isEmpty());press(-2);
    }
    @Test public void reserveQuietAndRestore(){
        ShadowAlarmManager.setCanScheduleExactAlarms(true);
        Reserve r=new Reserve(app);
        assertFalse(r.ringing());assertEquals(0,r.scheduled());
        long at=System.currentTimeMillis()+3600000;
        assertTrue(r.set(at));assertFalse(r.fire());
        new ReserveReceiver().onReceive(app,new Intent(Intent.ACTION_BOOT_COMPLETED));
        assertEquals(at,r.scheduled());assertFalse(r.ringing());
        r.cancel();assertEquals(0,r.scheduled());assertFalse(r.fire());
    }
    @Test public void reserveFiresOnlyOnce(){
        Reserve r=new Reserve(app);
        app.getSharedPreferences("reserve",0).edit().putLong("scheduled",System.currentTimeMillis()-1000).commit();
        assertTrue(r.fire());assertFalse(r.fire());assertTrue(r.ringing());
        new ReserveReceiver().onReceive(app,new Intent("local.wearable.tracker.STOP"));
        assertFalse(r.ringing());assertFalse(r.fire());
    }
    @Test public void revokedExactAlarm(){
        ShadowAlarmManager.setCanScheduleExactAlarms(false);
        Reserve r=new Reserve(app);assertFalse(r.set(System.currentTimeMillis()+120000));
        tap("Утро");tap("Режим и мантры");tap("Поставить разовый резерв");
        assertEquals(android.provider.Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,shadowOf(app).getNextStartedActivity().getAction());
        assertEquals(0,r.scheduled());
    }
    @Test public void cancelledPriorEveningNotCountedAsReserve(){
        ShadowAlarmManager.setCanScheduleExactAlarms(true);
        Reserve r=new Reserve(app);LocalDate next=LocalDate.now().plusDays(1);
        assertTrue(r.set(next.atTime(5,15).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()));
        r.cancel();assertEquals(0,r.scheduled());
        assertFalse("Tomorrow still marked planned after cancellation",r.planned(next));
    }
    @Test public void unfinishedRitualDistinguishedFromNoAttempt(){
        tap("Утро");tap("Режим и мантры");tap("Добавить мантры");inputs().get(0).setText("Я здесь\nЯ готов");saveDialog();
        app.onBackPressed();tap("Читать мантры");tap("Отметить вручную");tap("Выйти из чтения");
        assertFalse(has("Ритуал завершён"));
        assertFalse("Exit before completion indistinguishable from no attempt",all("ritual").isEmpty());
    }
    @Test public void mantraEditDeleteAndReturn(){
        tap("Утро");tap("Режим и мантры");tap("Добавить мантры");inputs().get(0).setText("Один\nДва");saveDialog();
        tap("Изменить мантры");inputs().get(0).setText("Два\nОдин");saveDialog();
        app.onBackPressed();tap("Читать мантры");assertTrue(has("Два"));tap("Отметить вручную");
        controller.pause().stop().restart().start().resume();idle();
        assertTrue(has("Один"));tap("Выйти из чтения");tap("Режим и мантры");tap("Изменить мантры");
        inputs().get(0).setText("");saveDialog();app.onBackPressed();assertFalse(has("Читать мантры"));
    }
    @Test public void movedNightSurvivesNewNightOnOriginalDate(){
        tap("Сон");tap("Записать сон");saveDialog();
        Entry first=all("sleep").get(0);
        String label=labels(root).stream().map(t->t.getText().toString()).filter(t->t.startsWith("Сон · ")).findFirst().orElseThrow();
        tap(label);press(-1);
        AlertDialog form=modal();
        controls().stream().filter(t->t.getText().toString().startsWith("Пробуждение ·")).findFirst().orElseThrow().performClick();idle();

        LocalDate moved=first.getEnd().toLocalDate().minusDays(2);
        if(moved.getMonth()!=first.getEnd().getMonth())panel("‹");panel(""+moved.getDayOfMonth());
        form.getButton(-1).performClick();idle();
        assertEquals(moved,all("sleep").get(0).getEnd().toLocalDate());
        tap("Записать сон");saveDialog();
        assertEquals("Non-overlapping dates must survive independently",2,all("sleep").size());
    }
    @Test public void manualPriorityAndRepeatHealth(){
        Entry manual=night(1,420);
        Entry hc=new Entry("sleep","hc/123",manual.getStart().minusHours(1),manual.getEnd(),"false",Map.of("source","hc","Asleep duration (min)","480"));
        insert(manual,hc);insert(hc);
        assertEquals(2,all("sleep").size());
        tap("Сон");assertTrue(has("88% от цели"));
        tap("Сон из Health Connect");tap("Удалить локальные записи Health Connect");press(-1);
        assertEquals(List.of(manual),all("sleep"));
    }
    @Test public void healthDeniedNoWrites(){
        tap("Сон");tap("Сон из Health Connect");tap("Выбрать разрешения");
        app.onRequestPermissionsResult(51,new String[]{"android.permission.health.READ_SLEEP"},new int[]{-1});
        assertTrue(has("Выберите данные в настройках"));
        assertTrue(all("sleep").isEmpty());
    }
    @Test public void offsetChangeAndStages(){
        Instant a=Instant.parse("2026-03-28T22:00:00Z");
        Instant b=a.plusSeconds(8*3600);
        Metadata meta=new Metadata.Builder().setId("fixture").setDataOrigin(new DataOrigin.Builder().setPackageName("local.demo").build()).build();
        var record=new SleepSessionRecord.Builder(meta,a,b).setStartZoneOffset(ZoneOffset.ofHours(1)).setEndZoneOffset(ZoneOffset.ofHours(2)).setStages(List.of(
            new SleepSessionRecord.Stage(a,a.plusSeconds(3600),STAGE_TYPE_SLEEPING_DEEP),
            new SleepSessionRecord.Stage(a.plusSeconds(3600),a.plusSeconds(7200),STAGE_TYPE_SLEEPING_REM),
            new SleepSessionRecord.Stage(a.plusSeconds(7200),b,STAGE_TYPE_SLEEPING_LIGHT))).build();
        Entry e=HealthReaderKt.convertSleep(record,b);
        assertEquals("480",e.getFields().get("Asleep duration (min)"));
        assertEquals("60",e.getFields().get("Deep (SWS) duration (min)"));
        assertEquals("60",e.getFields().get("REM duration (min)"));
        assertEquals("360",e.getFields().get("Light sleep duration (min)"));
        assertEquals(LocalDateTime.parse("2026-03-29T08:00"),e.getEnd());
        assertNull(HealthReaderKt.convertSleep(record,b.minusSeconds(1)));
    }
    @Test public void recoveryMinimumAndSource(){
        for(int i=0;i<8;i++){
            LocalDateTime t=LocalDate.now().minusDays(i).atTime(3,0);
            insert(new Entry("cycle","hc/"+i,t,t,"",Map.of("source","hc","origin","demo","Resting heart rate (bpm)","60","Heart rate variability (ms)","44")));
        }
        tap("Восстановление");
        assertTrue(has("Среднее за 7 дней")&&has("Health Connect")&&!has("Health Connect · demo"));
        assertTrue(has("HRV, мс") && has("Пульс покоя, уд/мин"));
        tap("Неделя");tap("Здоровье");assertTrue(has("44"));
    }
    @Test public void recoveryDoesNotMixSources(){
        for(int i=0;i<8;i++){
            LocalDateTime t=LocalDate.now().minusDays(i).atTime(3,0);
            insert(new Entry("cycle","hc/"+i,t,t,"",Map.of("source","hc","origin",i==0?"a":"b","Resting heart rate (bpm)","60")));
        }
        tap("Восстановление");
        assertTrue(has("нужно ещё 7 дней"));
        assertFalse(has("Среднее за 7 дней"));
    }
    @Test public void journalAddCancelAndDelete(){
        tap("История");tap("Журнал");tap("Добавить запись");press(-1);
        assertTrue(modal().isShowing() && all("journal").isEmpty());
        inputs().get(0).setText("Чтение");inputs().get(1).setText("20 минут");saveDialog();
        assertTrue(has("Чтение") && has("20 минут"));
        tap("Удалить запись");press(-2);assertEquals(1,all("journal").size());
        tap("Удалить запись");press(-1);assertTrue(all("journal").isEmpty());
    }
    @Test public void comparisonThreshold(){
        for(int i : new int[]{0,2,7,8,10})insert(night(i,420));
        tap("Сегодня");tap("Настройки");assertFalse(has("Сравнить недели"));
        insert(night(3,420));tap("Сегодня");tap("Неделя");tap("Сравнить недели");
        tap("Как изменился показатель «Сон»?");
        assertTrue(dialogHas("по 3 дням"));
        press(-1);assertTrue(has("6 из 30"));
    }
    void spinners(View v,List<Spinner> result){
        if(v instanceof Spinner sp)result.add(sp);
        if(v instanceof ViewGroup g)for(int i=0;i<g.getChildCount();i++)spinners(g.getChildAt(i),result);
    }
    @Test public void yearHistoryAndPeriodSwitch(){
        for(int i=0;i<365;i++)insert(night(i,400+i%65));
        tap("Неделя");tap("Тренды");
        assertTrue(has("7 из 7"));
        for(int i : new int[]{2,0}){
            tap(i==2?"180 дн.":"7 дн.");
            assertTrue(has(i==2?"180 из 180":"7 из 7"));
        }
    }
    @Test public void strengthRepeatSetsAndTemplate(){
        tap("Активность");tap("Записать силовую");
        inputs().get(1).setText("21");inputs().get(2).setText("Жим");inputs().get(3).setText("8");inputs().get(4).setText("50");
        inside("Добавить подход");
        assertEquals("Жим",inputs().get(5).getText().toString());
        inputs().get(6).setText("6");saveDialog();assertTrue(has("700 кг"));
        tap("Повторить тренировку");assertEquals(8,inputs().size());saveDialog();
        assertEquals(2,all("workout").size());
    }
    @Test public void strengthInvalidThenRemove(){
        tap("Активность");tap("Записать силовую");
        inputs().get(1).setText("30");inputs().get(2).setText("Жим");inputs().get(3).setText("0");
        press(-1);assertTrue(all("workout").isEmpty());
        inside("Убрать подход");press(-1);assertTrue(all("workout").isEmpty());press(-2);
    }
    @Test public void intervalRunningOffline(){
        tap("Активность");tap("Интервалы");
        for(EditText f:inputs())f.setText("2");
        press(-1);assertTrue(dialogHas("Работа"));waitSec(2);assertTrue(dialogHas("Отдых"));
        waitSec(2);assertTrue(dialogHas("Работа"));waitSec(2);assertTrue(dialogHas("Готово"));press(-2);
    }
    @Test public void breathAndCancel(){
        quick("Дыхательная пауза");press(-1);assertTrue(dialogHas("Вдох"));
        waitSec(4);assertTrue(dialogHas("Выдох"));press(-2);waitSec(12);assertFalse(modal().isShowing());
    }
    @Test public void dataRestoreRoundtripAndNoDuplicates(){
        var e=night(2,420); LocalDateTime t=e.getEnd();
        List<Entry> history=List.of(e,new Entry("cycle","hc/synthetic",t,t,"",Map.of("source","hc","origin","example","Resting heart rate (bpm)","63")),
          new Entry("settings","program",t,t,"",Map.of("phrases","[\"Фраза\"]","target","05:10")),
          new Entry("morning",t.toLocalDate().toString(),t,t,"",Map.of("cause","SELF","target","05:00","radius","15")),
          new Entry("workout","ex",t,t,"Тест",Map.of("Duration (sec)","230")),new Entry("journal","j",t,t,"Чтение",Map.of("Answer","Да")),
          new Entry("ritual","r",t,t,"Вручную",Map.of()),new Entry("pulse","p",t,t,"",Map.of("avg","72")));
        char[] pass="test-password".toCharArray();
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        Backup.INSTANCE.write(out,pass,history);
        try(LocalHistory db=new LocalHistory(app)){
            var records=Backup.INSTANCE.read(new ByteArrayInputStream(out.toByteArray()),pass);
            db.save(records);db.save(records);assertEquals(history.size(),db.all().size());
            assertEquals(new HashSet<>(history),new HashSet<>(db.all()));
        }
        tap("Утро");assertTrue(has("Читать мантры"));tap("Режим и мантры");assertTrue(has("Подъём в 05:10"));
    }
    @Test public void invalidSettingRejectedBeforeRestore(){
        var t=LocalDateTime.now();
        var broken=new Entry("settings","program",t,t,"",Map.of("target","bad_time"));
        char[] key="test-password".toCharArray();var out=new ByteArrayOutputStream();
        Backup.INSTANCE.write(out,key,List.of(broken));
        try {
            var records=Backup.INSTANCE.read(new ByteArrayInputStream(out.toByteArray()),key);
            try(LocalHistory db=new LocalHistory(app)){db.save(records);}
        }catch(IllegalArgumentException ex){return;}
        tap("Утро");
        assertNotEquals("bad_time",all("settings").get(0).getFields().get("target"));
    }
    @Test public void filePickerLocalOnly(){
        tap("Сегодня");tap("Настройки");tap("Создать копию");
        Intent i=shadowOf(app).getNextStartedActivity();
        assertEquals(Intent.ACTION_CREATE_DOCUMENT,i.getAction());assertTrue(i.getBooleanExtra(Intent.EXTRA_LOCAL_ONLY,false));
        app.onActivityResult(31,Activity.RESULT_CANCELED,null);
        tap("Восстановить из копии");
        Intent j=shadowOf(app).getNextStartedActivity();
        assertEquals(Intent.ACTION_OPEN_DOCUMENT,j.getAction());assertTrue(j.getBooleanExtra(Intent.EXTRA_LOCAL_ONLY,false));
        assertTrue(all("settings").isEmpty());
    }
    // Inject only at the transport boundary. No radio or real GATT profile is involved.
    void signal(Integer bpm, boolean contact,boolean profile) throws Exception {
        Strap owner=Strap.Companion.get(app);
        var update=BleSession.class.getDeclaredMethod("update",ReadingState.class);
        update.setAccessible(true);
        var h=bpm==null?null:new HeartRate(bpm,List.of(840,860),contact,null);
        update.invoke(owner.getSession(),new ReadingState("Test",false,List.of(),true,false,true,h,
            bpm==null?null:SystemClock.elapsedRealtime(),72,"4.0","WHOOP",profile,false));
        idle();
    }
    @Test public void pulseFreshnessContactAndBattery() throws Exception {
        tap("Подключить WHOOP");signal(71,true,true);
        assertTrue(has("Пульс в реальном времени")&&has("Заряд · 72%"));waitSec(9);
        assertTrue(has("Последний пульс получен")&&!has("Пульс в реальном времени"));
        signal(77,false,true);assertTrue(has("прилегал к коже"));assertFalse(has("Пульс в реальном времени"));
        signal(null,true,false);assertTrue(has("Broadcast Heart Rate"));
    }
    @Test public void noWrongBandOnForget() throws Exception {
        insert(night(1,420));
        app.getSharedPreferences("strap",0).edit().putString("address","02:00:00:00:00:33").commit();
        assertTrue(Strap.Companion.get(app).getSession().hasSavedDevice());
        Strap.Companion.get(app).getSession().forget();
        assertFalse(Strap.Companion.get(app).getSession().hasSavedDevice());assertEquals(1,all("sleep").size());
    }
    @Test public void minuteSaveAndStop() throws Exception {
        var owner=Strap.Companion.get(app);
        signal(60,true,true);owner.start();waitSec(1);signal(80,true,true);owner.stop();
        // Drain the single writer before checking committed rows.
        var f=Strap.class.getDeclaredField("worker");f.setAccessible(true);
        ((java.util.concurrent.ExecutorService)f.get(owner)).submit(()->{}).get(5,java.util.concurrent.TimeUnit.SECONDS);
        int n=all("pulse").size();
        assertTrue(n>=1&&n<=2);assertFalse(owner.getMonitoring());
        assertEquals(2,all("pulse").stream().mapToInt(e->Integer.parseInt(e.getFields().get("count"))).sum());
        waitSec(1);signal(92,true,true);assertEquals(n,all("pulse").size());
    }
    @Test public void wearableDropsAndWorkoutResumes() throws Exception {
        var workout=Robolectric.buildActivity(WorkoutActivity.class);
        workout.get().setTheme(android.R.style.Theme_Material_NoActionBar);workout.setup();
        root=workout.get().getWindow().getDecorView();
        try{
            List<EditText> fields=labels(root).stream().filter(t->t instanceof EditText).map(t->(EditText)t).toList();
            fields.get(1).setText("280");tap("Начать");assertNotNull(fields.get(1).getError());
            fields.get(1).setText("200");tap("Начать");signal(120,true,true);waitSec(2);
            assertTrue(has("зона 2"));
            Strap.Companion.get(app).getSession().disconnect("Разрыв",true);waitSec(3);
            assertTrue(has("нет свежих данных"));signal(180,true,true);waitSec(2);tap("Пауза");
            tap("Сохранить тренировку");
            var data=all("workout").get(0).getFields();
            assertEquals("4",data.get("HR observations"));
            assertEquals("150",data.get("Average HR (bpm)"));assertEquals("180",data.get("Max HR (bpm)"));
            assertEquals("2",data.get("Zone 2 (sec)"));assertEquals("2",data.get("Zone 5 (sec)"));
        }finally{workout.pause().stop().destroy();}
    }
    @Test public void workoutRealBackgroundPause(){
        var workout=Robolectric.buildActivity(WorkoutActivity.class);
        workout.get().setTheme(android.R.style.Theme_Material_NoActionBar);workout.setup();
        root=workout.get().getWindow().getDecorView();
        try{
            tap("Начать");waitSec(3);workout.pause().stop();waitSec(12);workout.restart().start().resume();idle();
            assertTrue(has("Продолжить"));tap("Продолжить");waitSec(2);tap("Сохранить тренировку");
            assertEquals("5",all("workout").get(0).getFields().get("Duration (sec)"));
        }finally{workout.pause().stop().destroy();}
    }
    @Test public void healthEmptyWindowAndSleepSource(){
        var t=night(1,480);
        insert(new Entry("sleep","hc/empty",t.getStart(),t.getEnd(),"false",Map.of("source","hc","elapsed","480","origin","local.demo")));
        tap("Сон");assertTrue(has("Интервал 8 ч")&&has("Фактическое время сна не указано"));
        assertFalse(has("% от цели")||has("Сон за 7 дней"));
    }
    @Test public void backupPreservesReserveEvidenceWhenEditing(){
        LocalDate d=LocalDate.now();var t=d.atStartOfDay();
        Entry morning=new Entry("morning",d.toString(),t,t,"",Map.of("cause","SELF","target","00:00","radius","15","reserveFired","true","reservePlanned","true"));
        ByteArrayOutputStream data=new ByteArrayOutputStream();
        char[] password="test-password".toCharArray();
        Backup.INSTANCE.write(data,password,List.of(morning));
        insert(Backup.INSTANCE.read(new ByteArrayInputStream(data.toByteArray()),password).get(0));
        tap("Утро");assertTrue(has("Сигнал сработал до отметки"));
        tap("Изменить отметку");inputs().get(1).setText("4");saveDialog();
        assertEquals("Editing alertness reset the historical signal flag","true",all("morning").get(0).getFields().get("reserveFired"));
    }
    @Test public void cancelledLiveRitualDoesNotChangeWake(){
        tap("Утро");tap("Отметить пробуждение");saveDialog();
        Entry before=all("morning").get(0);
        tap("Режим и мантры");tap("Добавить мантры");inputs().get(0).setText("Доброе утро");saveDialog();
        app.onBackPressed();tap("Читать мантры");tap("Включить микрофон");
        app.onRequestPermissionsResult(21,new String[]{"android.permission.RECORD_AUDIO"},new int[]{-1});
        tap("Отметить вручную");tap("К утру");
        assertEquals(before,all("morning").get(0));
        assertEquals("Вручную",all("ritual").get(0).getLabel());
    }
    @Test public void legacyHistoryReadableNoCsv(){
        var t=LocalDateTime.now();
        insert(new Entry("cycle","legacy",t,t,"",Map.of("Recovery score %","73")));
        tap("Неделя");tap("Здоровье");assertTrue(has("73")&&has("Архив WHOOP"));
        tap("Сегодня");assertTrue(has("WHOOP · 73%"));assertFalse(has("CSV"));
    }
    @Test public void pulseServiceHasStopAndNoDuplicateSession() throws Exception {
        bt();
        signal(77,true,true);
        var owner=Strap.Companion.get(app);
        var ctl=Robolectric.buildService(PulseService.class).create();
        try{
            PulseService service=ctl.get();service.onStartCommand(new Intent(),0,1);idle();
            assertTrue(owner.getMonitoring());var notice=shadowOf(service).getLastForegroundNotification();
            assertNotNull(notice);
            assertEquals("Остановить",notice.actions[0].title.toString());
            service.onStartCommand(new Intent(),0,2);idle();
            assertSame(owner,Strap.Companion.get(service));
            service.onStartCommand(new Intent().setAction("stop"),0,3);
            assertTrue(shadowOf(service).isStoppedBySelf());
        }finally{ctl.destroy();}
        var f=Strap.class.getDeclaredField("worker");f.setAccessible(true);
        ((java.util.concurrent.ExecutorService)f.get(owner)).submit(()->{}).get(5,java.util.concurrent.TimeUnit.SECONDS);
        assertFalse(owner.getMonitoring());assertEquals(1,all("pulse").size());
    }
    @Test public void monitorPermissionDeniedDoesNotRecord() throws Exception {
        signal(78,true,true);
        app.onRequestPermissionsResult(52,new String[]{"android.permission.POST_NOTIFICATIONS"},new int[]{-1});
        assertFalse(Strap.Companion.get(app).getMonitoring());assertTrue(all("pulse").isEmpty());
    }
    @Test public void stopStaleAlarm(){
        Reserve r=new Reserve(app);
        app.getSharedPreferences("reserve",0).edit().putLong("scheduled",System.currentTimeMillis()-660000).commit();
        assertFalse(r.fire());assertFalse(r.ringing());r.restore();assertEquals(0,r.scheduled());
    }
    @Test public void progressBoundaryAndCrossMidnight(){
        LocalTime target=LocalTime.of(5,0);
        for(int min:new int[]{-16,-15,0,15,16}){
            Morning m=new Morning(target.plusMinutes(min),Cause.SELF,target,15,3,null,false,false,false,false);
            assertEquals(Math.abs(min)<=15,m.getSuccess());
        }
        var plan=new DayPlan(LocalTime.of(0,5),480,15,15);
        assertEquals("23:50–00:20",plan.getWindow());assertEquals(LocalTime.of(15,50),plan.getBed());
    }
    @Test public void currentSleepPlanAfterRotation(){
        tap("Настройки");tap("Режим и мантры");tap("Изменить план сна");inputs().get(0).setText("7");saveDialog();
        tap("Сегодня");tap("Сон");tap("Сон из Health Connect");
        controller.recreate();app=controller.get();root=app.getWindow().getDecorView();idle();
        assertTrue(has("Выбрать разрешения"));app.onBackPressed();
        assertTrue(has("21:45") && has("Записать сон"));
    }
    @Test public void recoveryNoDataAfterRemovingHealth(){
        var t=LocalDateTime.now();
        insert(new Entry("cycle","hc/a",t,t,"",Map.of("source","hc","origin","demo","Resting heart rate (bpm)","60")));
        tap("Сегодня");tap("Настройки");tap("Источники данных");tap("Удалить локальные записи Health Connect");press(-2);
        assertEquals(1,all("cycle").size());tap("Удалить локальные записи Health Connect");press(-1);
        assertEquals(0,all("cycle").size());tap("Сегодня");tap("Восстановление");assertFalse(has("Пульс покоя, уд/мин"));
    }
    @Test public void oldManualKeyDoesNotCollideWithNewSession(){
        Entry first=night(3,480);
        String oldKey="manual/"+first.getStart();
        Entry old=new Entry("sleep",oldKey,first.getStart(),first.getEnd(),"false",first.getFields());
        insert(old);
        try(LocalHistory db=new LocalHistory(app)){
            db.saveManualSleep(old,old.getStart().minusDays(1),old.getEnd().minusDays(1),false,old.getFields());
            db.saveManualSleep(null,old.getStart(),old.getEnd(),false,old.getFields());
            assertEquals(2,all("sleep").size());
            assertTrue(all("sleep").stream().anyMatch(e->e.getKey().equals(oldKey)&&e.getEnd().equals(old.getEnd().minusDays(1))));
            assertTrue(all("sleep").stream().anyMatch(e->!e.getKey().equals(oldKey)&&e.getEnd().equals(old.getEnd())));
        }
    }

    @Test public void overlapBlockedButAdjacentAllowed(){
        Entry a=night(3,480);
        insert(a);
        try(LocalHistory db=new LocalHistory(app)){
            Map<String,String> f=Map.of("source","manual","Asleep duration (min)","30");
            assertThrows(IllegalArgumentException.class,()->db.saveManualSleep(null,a.getEnd().minusMinutes(15),a.getEnd().plusMinutes(15),true,f));
            assertEquals(List.of(a),all("sleep"));
            db.saveManualSleep(null,a.getEnd(),a.getEnd().plusMinutes(30),true,f);
            assertEquals(2,all("sleep").size());
            var nap=all("sleep").get(0);
            assertThrows(IllegalArgumentException.class,()->db.saveManualSleep(nap,a.getStart(),a.getStart().plusMinutes(30),true,f));
            assertEquals(List.of(nap,a),all("sleep"));
        }
    }

    @Test public void manualCanOverrideHealthAndStaleFormCannotUndoEdit(){
        Entry a=night(2,480);
        Entry health=new Entry("sleep","hc/only",a.getStart(),a.getEnd(),"false",Map.of("source","hc","elapsed","480"));
        insert(health);
        try(LocalHistory db=new LocalHistory(app)){
            db.saveManualSleep(null,a.getStart(),a.getEnd(),false,a.getFields());
            Entry manual=DayPlanKt.mainNights(all("sleep")).get(0);
            assertEquals("manual",manual.getFields().get("source"));
            db.delete(manual);
            assertThrows(IllegalArgumentException.class,()->db.saveManualSleep(manual,a.getStart(),a.getEnd(),true,manual.getFields()));
            assertEquals(List.of(health),all("sleep"));
        }
    }

    @Test public void interruptedReadingKeepsOnlyProgressAcrossRecreation(){
        tap("Утро");tap("Режим и мантры");tap("Добавить мантры");inputs().get(0).setText("Один\nДва");saveDialog();
        app.onBackPressed();tap("Читать мантры");tap("Отметить вручную");
        controller.recreate();app=controller.get();root=app.getWindow().getDecorView();idle();
        assertTrue(has("Фраза 2 из 2"));
        app.onBackPressed();idle();
        assertTrue(has("Не завершено · 1 из 2"));
        assertEquals(1,all("ritual").size());
        assertEquals(Map.of("done","1","total","2"),all("ritual").get(0).getFields());
        tap("Читать мантры");tap("Отметить вручную");tap("Отметить вручную");tap("К утру");
        assertEquals(2,all("ritual").size());
        assertTrue(has("Вручную · 2 из 2")&&has("Не завершено · 1 из 2"));
    }

    @Test public void changingAlarmDateClearsOldPlan(){
        ShadowAlarmManager.setCanScheduleExactAlarms(true);
        var reserve=new Reserve(app);
        LocalDate d=LocalDate.now().plusDays(1);
        long at=d.atTime(5,15).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
        long next=d.plusDays(1).atTime(5,15).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
        assertTrue(reserve.set(at));assertTrue(reserve.planned(d));
        assertTrue(reserve.set(next));assertFalse(reserve.planned(d));assertTrue(reserve.planned(d.plusDays(1)));
        reserve.cancel();assertFalse(reserve.planned(d.plusDays(1)));
    }

    @Test public void earlyWakeRemainsBeforeReserve(){
        var reserve=new Reserve(app);
        LocalDate d=LocalDate.now().minusDays(1);
        long at=d.atTime(5,0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
        app.getSharedPreferences("reserve",0).edit().putLong("cancelledAt",at+60000).putLong("cancelledSince",at-3600000).commit();
        assertTrue(reserve.plannedAtWake(d,at));
        assertFalse(reserve.plannedAtWake(d,at+120000));
        assertFalse(reserve.plannedAtWake(d.plusDays(1),at+86400000));
    }

    @Test public void lateMalformedRecordNeverChangesHistory(){
        Entry before=night(3,480);
        insert(before);
        LocalDateTime t=before.getEnd();
        for(Map<String,String> fields:List.of(Map.of("goal","0"),Map.of("target","31:13"),
                Map.of("radius","-1"),Map.of("latency","abc"),Map.of("phrases","not-an-array"))){
            var invalid=new Entry("settings","program",t,t,"",fields);
            rejectPayload(List.of(night(1,370),invalid));
        }
        rejectPayload(List.of(night(1,360),night(1,380)));
        rejectPayload(List.of(night(1,360),new Entry("morning",t.toLocalDate().toString(),t,t,"",Map.of("cause","UNKNOWN"))));
        rejectPayload(List.of(night(1,360),new Entry("workout","strength/example",t,t,"",Map.of("source","strength","sets","bad","volume","100"))));
        assertEquals(List.of(before),all("sleep"));
        assertTrue(all("settings").isEmpty());
    }

    void rejectPayload(List<Entry> records){
        var bytes=new ByteArrayOutputStream();char[] pass="test-password".toCharArray();
        Backup.INSTANCE.write(bytes,pass,records);
        try(LocalHistory db=new LocalHistory(app)){
            assertThrows(Backup.InvalidContents.class,()->db.save(Backup.INSTANCE.read(new ByteArrayInputStream(bytes.toByteArray()),pass)));
        }
    }

    @Test public void legacyBadTargetCanBeCorrected(){
        var t=LocalDateTime.now();
        insert(new Entry("settings","program",t,t,"",Map.of("target","invalid")));
        tap("Утро");tap("Режим и мантры");assertTrue(has("Подъём в 05:00"));
        tap("Изменить план сна");saveDialog();
        assertEquals("05:00",all("settings").get(0).getFields().get("target"));
    }

    void filledDay() throws Exception {
        var t=LocalDate.now().atTime(5,3);
        insert(night(0,456),night(1,492),night(3,410),night(4,421),night(5,465),night(6,488),
            new Entry("morning",t.toLocalDate().toString(),t,t,"",Map.of("alertness","4","cause","SELF","target","05:00","radius","15")),
            new Entry("workout","test",t,t.plusMinutes(32),"Бег",Map.of("Duration (sec)","1920")));
        signal(71,true,true);
        tap("Сегодня");tap("Настройки");tap("Сегодня");
        assertTrue(has("Бодрость 4 из 5") && has("71 уд/мин"));
    }
    @Test public void populatedTodayAndSleep() throws Exception {
        filledDay();capture("day");tap("Сон");capture("populated_sleep");
    }
    @Test @Config(qualifiers="ru-rRU-w320dp-h640dp-xhdpi")
    public void narrowConnectedDay() throws Exception {
        filledDay();capture("compact_day");
        assertEquals(1,((TextView)find("Сегодня")).getLineCount());
        assertEquals(1,((TextView)find("♥  71 уд/мин")).getLineCount());
    }
    @Test public void secondReadingStep() throws Exception {
        tap("Утро");tap("Режим и мантры");tap("Добавить мантры");
        inputs().get(0).setText("Я спокоен.\nЯ выбираю, чему уделить внимание.\nЯ готов к новому дню.");
        saveDialog();app.onBackPressed();tap("Читать мантры");tap("Отметить вручную");capture("reading");
    }
    @Test public void nestedSourcesRememberPreviousScreen() {
        tap("Восстановление");tap("Источники данных");tap("Браслет");
        controller.recreate();app=controller.get();root=app.getWindow().getDecorView();idle();
        app.onBackPressed();idle();assertTrue(has("О данных"));
        app.onBackPressed();idle();assertTrue(has("Пока нет записей"));
        app.onBackPressed();idle();assertTrue(has("События дня"));
    }
    @Test public void homeFollowsConnectionWithoutReopening() throws Exception {
        signal(71,true,true);idle();
        assertTrue(find("♥  71 уд/мин").isShown());
        waitSec(9);assertTrue(find("●  На связи").isShown());
    }
    @Test public void searchContinuesWhenReturningFromHome() {
        bt();tap("Подключить WHOOP"); waitSec(8);
        app.onBackPressed();idle();tap("Поиск…");waitSec(5);
        assertTrue(has("WHOOP не найден"));
    }

    @Test public void lessThanGoalIsNeverAFullGoal() {
        insert(night(1,479));tap("Сон");
        assertTrue(has("99% от цели") && has("не хватило 1 мин"));
        assertFalse(has("Цель достигнута"));
        insert(night(1,480));tap("Сегодня");tap("Сон");
        assertTrue(has("100% от цели") && has("Цель достигнута"));
    }
    @Test public void hideInapplicableActions() {
        tap("Сегодня");tap("Настройки");tap("Браслет");
        assertFalse(labels(root).stream().anyMatch(t -> t.isShown() && t.getText().toString().contains("Фоновая запись сохраняет")));
        app.onBackPressed();tap("Источники данных");
        assertFalse(has("Удалить локальные записи Health Connect"));
    }
    ScrollView scrollOf(View label) {
        while (!(label instanceof ScrollView)) label=(View)label.getParent();
        return (ScrollView)label;
    }
    @Test @Config(qualifiers="ru-rRU-w320dp-h640dp-xhdpi")
    public void sourcesScrollReturnsWithBackButton() throws Exception {
        tap("Сегодня");tap("Настройки");tap("Источники данных");
        var scroller=scrollOf(find("О данных"));
        scroller.scrollTo(0,2000);idle();
        int y=scroller.getScrollY();assertTrue(y>0);
        tap("Браслет");tap("‹  Источники данных");idle();
        var restored=scrollOf(find("О данных"));
        assertEquals(y,restored.getScrollY());
        capture("sources_back");
    }
    @Test public void chooseConnectedBandAfterLeavingSearch() throws Exception {
        bt();
        var manager=app.getApplication().getSystemService(BluetoothManager.class);
        var band=manager.getAdapter().getRemoteDevice("02:00:00:00:00:33");
        shadowOf(band).setName("WHOOP 4.0");
        shadowOf(manager).addDevice(BluetoothProfile.GATT,BluetoothProfile.STATE_CONNECTED,band);
        tap("Подключить WHOOP");app.onBackPressed();waitSec(13);tap("Выбрать  ›");
        assertTrue(has("WHOOP 4.0") && has("Уже подключено к Samsung"));
        assertFalse(has("Идёт поиск"));
    }
    @Test public void tabsDiscardOldBackPath() {
        tap("Восстановление");tap("Источники данных");tap("Браслет");
        tap("История");tap("Журнал");app.onBackPressed();idle();
        assertTrue(has("Сводка дня"));
        app.onBackPressed();idle();assertTrue(has("События дня"));
    }

    void selectOption(int i){
        var items=new ArrayList<Spinner>();
        spinners(modal().getWindow().getDecorView(),items);
        items.get(0).setSelection(i);idle();
    }
    void visitMore(String label){if(label.equals("Источники данных")){tap("Сегодня");tap("Настройки");}else tap(label.equals("Журнал")?"История":"Неделя");tap(label);}
    void addHabit(int i, String answer) {
        var t=LocalDate.now().minusDays(i).atTime(17,0);
        insert(new Entry("journal","habit/"+i,t,t,"Прогулка",Map.of("Answer",answer,"source","manual")));
    }
    @Test public void habitEditReplacesOnlyThatDay() {
        visitMore("Журнал");tap("Отметить привычку");
        inputs().get(0).setText("Прогулка");press(-1);assertTrue(dialogHas("Отметьте"));
        selectOption(1);inputs().get(1).setText("2 км");saveDialog();
        assertTrue(has("2 км"));tap("Изменить ответ");selectOption(2);saveDialog();
        assertEquals(1,all("journal").size());assertEquals("Нет",all("journal").get(0).getFields().get("Answer"));
        assertEquals("2 км",all("journal").get(0).getFields().get("Notes"));
    }
    @Test public void habitIsComparedToNextMorning() throws Exception {
        for(int i=1;i<=10;i++) {addHabit(i,i<=5?"Да":"Нет");insert(night(i-1,i<=5?490:450));}
        addHabit(11,"пропуск");insert(night(10,95));
        visitMore("Журнал");tap("Связи привычек");assertTrue(has("Разница +40 мин") || has("Разница +40,0 мин"));
        capture("patterns");
    }
    @Test public void missingIsNotNo(){
        for(int i=1;i<=7;i++){addHabit(i,"Да");insert(night(i-1,450));}
        visitMore("Журнал");tap("Связи привычек");assertTrue(has("«Нет» · 5"));assertFalse(has("Разница +"));
    }
    @Test public void weekWithTwoWorkoutsCountsOneDay() throws Exception {
        var t=LocalDate.now().atTime(6,0);
        insert(night(0,480),new Entry("workout","w1",t,t.plusMinutes(25),"Бег",Map.of("Duration (sec)","1500")),
            new Entry("workout","w2",t,t.plusMinutes(35),"Бег",Map.of("Duration (sec)","2100")));
        tap("Неделя");tap("План недели");tap("Создать план");saveDialog();
        assertTrue(has("1 из 3 дн.") && has("1 из 5 дн."));
        tap("Отметить привычку");selectOption(1);saveDialog();
        capture("goals");
        tap("Прошлая неделя");assertTrue(has("На эту неделю целей нет"));tap("Текущая неделя");assertTrue(has("Изменить цели"));
        tap("Удалить план");press(-1);assertTrue(all("plan").isEmpty());
    }
    @Test public void weekBoundariesAndValidation(){
        assertEquals(LocalDate.of(2026,12,28),InsightsKt.monday(LocalDate.of(2027,1,3)));
        tap("Неделя");tap("План недели");tap("Создать план");inputs().get(0).setText("8");press(-1);
        assertTrue(dialogHas("от 0 до 7"));assertTrue(all("plan").isEmpty());press(-2);
    }
    @Test public void previousDayCalendarOnlyShowsItsData() throws Exception {
        insert(night(0,440),night(1,380));addHabit(1,"Нет");
        tap("История");assertTrue(has("7 ч 20 мин"));tap("День назад");assertTrue(has("6 ч 20 мин") && has("Прогулка · Нет"));
        controller.recreate();app=controller.get();root=app.getWindow().getDecorView();idle();
        assertTrue(has("6 ч 20 мин"));capture("calendar");
        tap("Вернуться к текущему дню");assertFalse(find("День вперёд").isEnabled());
    }
    @Test public void napTimerSurvivesRecreation() {
        var start=LocalDateTime.now().minusMinutes(42).withSecond(0).withNano(0);
        app.getSharedPreferences("sleep_clock",0).edit().putString("start",start.toString()).putBoolean("nap",true).commit();
        tap("Сон");assertTrue(has("Идёт дневной сон"));
        controller.recreate();app=controller.get();root=app.getWindow().getDecorView();idle();
        tap("Завершить сон");press(-2);assertTrue(has("Идёт дневной сон"));
        tap("Завершить сон");saveDialog();assertEquals("true",all("sleep").get(0).getLabel());
        assertTrue(has("Начать сон"));assertFalse(has("Баланс за 7 дней"));
    }
    @Test public void sleepTimerStartDiscard(){
        tap("Сон");tap("Начать сон");
        panel("Ночной сон");
        assertTrue(has("Идёт ночной сон"));
        tap("Отменить таймер");press(-1);assertTrue(all("sleep").isEmpty());assertTrue(has("Начать сон"));
    }
    @Test public void partialBedtimeDoesNotChangeGoal(){
        tap("Настройки");tap("Режим и мантры");tap("Изменить план сна");selectOption(1);saveDialog();tap("Сегодня");tap("Сон");
        assertTrue(has("21:57") && has("85%") && has("Цель сна · 8 ч"));
        insert(night(1,408));tap("Сегодня");tap("Сон");assertTrue(has("85% от цели 8 ч"));
    }
    @Test public void balanceDoesNotCountNapOrMissingAsDebt() {
        insert(night(1,420),night(3,530));
        var n=night(2,35);insert(new Entry("sleep","n",n.getStart(),n.getEnd(),"true",n.getFields()));
        tap("Сон");assertTrue(has("−1 ч") && has("данных за 2 из 7") && has("отдельно · 35 мин"));
        assertFalse(has("Пар соседних дней"));
    }
    @Test public void midnightDeviation(){
        var d=LocalDate.now();
        var a=d.minusDays(2).atTime(23,55);var b=d.minusDays(1).atTime(0,5);
        var r=InsightsKt.sleepBalance(List.of(new Entry("sleep","a",a.minusHours(8),a,"false",Map.of()),
            new Entry("sleep","b",b.minusMinutes(8),b,"false",Map.of())),480,d);
        assertEquals(Integer.valueOf(10),r.getDeviation());
    }
    @Test public void dailyStepsAreNotAddedTwice(){
        var day=LocalDate.now();
        insert(HealthReaderKt.dailyMetric(Trend.STEPS,day,2750,"test"));insert(HealthReaderKt.dailyMetric(Trend.STEPS,day,4020,"test"));
        assertEquals(1,all("cycle").size());assertNull(HealthReaderKt.dailyMetric(Trend.STEPS,day,-1,"test"));
        assertNull(HealthReaderKt.dailyMetric(Trend.DISTANCE,day,Double.NaN,"test"));
        tap("История");assertTrue(has("4020"));assertFalse(has("2750"));
    }
    @Test public void hiddenModeAndWidget() throws Exception {
        insert(night(0,455),HealthReaderKt.dailyMetric(Trend.STEPS,LocalDate.now(),7890,"test"));
        tap("Настройки");tap("Настроить главную");inside("Шаги");saveDialog();
        assertTrue(has("7890"));capture("custom_home");
        try(LocalHistory db=new LocalHistory(app)){
            assertTrue(OverviewWidgetKt.widgetSummary(db,LocalDate.now()).contains("7890"));
            tap("Настройки");tap("Настроить главную");inside("Скрыть показатели на главной и в виджете");saveDialog();
            signal(78,true,true);idle();
            assertFalse(has("7890")||has("7 ч 35 мин")||has("78 уд/мин"));
            assertEquals("Показатели скрыты",OverviewWidgetKt.widgetSummary(db,LocalDate.now()));
            capture("private_home");
        }
    }
    @Test public void strengthPersonalRecords() {
        var d=LocalDateTime.now();
        insert(new Entry("workout","w",d,d,"Силовая",Map.of("source","strength","volume","600","sets","Жим|10|40\nжим|4|50")));
        tap("Активность");tap("Рекорды");assertTrue(has("50,0 кг") && has("600,0 кг") && has("повторений · 10"));
    }
    @Test public void pdfRangeAndDestination() throws Exception {
        insert(night(1,420),night(3,480));
        visitMore("Отчёт");assertTrue(has("450 мин"));tap("Выбрать 180 дней");assertTrue(has("2 из 180"));
        capture("report");tap("Предпросмотр");assertTrue(dialogHas("Страница 1 из 6"));
        inside("Далее");assertTrue(dialogHas("Страница 2 из 6"));inside("Назад");press(-1);tap("Сохранить PDF");
        Intent i=shadowOf(app).getNextStartedActivity();assertEquals("application/pdf",i.getType());
        assertTrue(i.getBooleanExtra(Intent.EXTRA_LOCAL_ONLY,false));
        try(LocalHistory db=new LocalHistory(app)){
            for(int n:new int[]{30,180}){
                var report=new Report(db,LocalDate.now(),n);
                assertEquals(n/30,report.getPageCount());
                for(int j=0;j<report.getPageCount();j++){
                    var bitmap=android.graphics.Bitmap.createBitmap(595,842,android.graphics.Bitmap.Config.ARGB_8888);
                    report.draw(new android.graphics.Canvas(bitmap),j);
                    assertNotEquals(bitmap.getPixel(22,112),bitmap.getPixel(22,133));
                    if(n==30)try(var out=new FileOutputStream(System.getProperty("shots")+"/preview.png")){
                        bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,out);
                    }
                }
            }
        }
    }
    @Test public void workoutGoalDoesNotIncludePause() throws Exception {
        var ctl=Robolectric.buildActivity(WorkoutActivity.class);
        ctl.get().setTheme(android.R.style.Theme_Material_NoActionBar);ctl.setup();
        root=ctl.get().getWindow().getDecorView();
        try {
            tap("Вид занятия");modal().getListView().performItemClick(null,0,0);idle();
            tap("Цель по времени");modal().getListView().performItemClick(null,1,1);idle();
            assertTrue(has("Осталось 05:00"));tap("Начать");waitSec(4);tap("Пауза");waitSec(8);
            assertTrue(has("Осталось 04:56"));capture("timed");
            tap("Сохранить тренировку");
            assertEquals("Бег",all("workout").get(0).getLabel());
            assertEquals("5",all("workout").get(0).getFields().get("Time target (min)"));
        } finally {ctl.pause().stop().destroy();}
    }
    @Test public void weekdayScheduleAndFallback(){
        tap("Настройки");tap("Период дня");panel("Перед сном");
        tap("Утро");tap("Режим и мантры");tap("Расписание по дням");
        inputs().get(0).setText("32:00");press(-1);assertTrue(dialogHas("формате ЧЧ:ММ"));
        for(var field:inputs())field.setText("06:45");
        saveDialog();assertTrue(has("Подъём в 06:45"));
        tap("Сегодня");assertTrue(has("06:45"));tap("Утро");tap("Режим и мантры");tap("Расписание по дням");
        for(var field:inputs())field.setText("");
        saveDialog();assertTrue(has("Подъём в 05:00"));
    }
    @Test public void scheduleDoesNotAlterPastMorning(){
        tap("Утро");tap("Отметить пробуждение");saveDialog();
        tap("Режим и мантры");tap("Расписание по дням");for(var f:inputs())f.setText("08:25");saveDialog();app.onBackPressed();
        tap("Изменить отметку");saveDialog();
        assertEquals("05:00",all("morning").get(0).getFields().get("target"));
        tap("Режим и мантры");assertTrue(has("Подъём в 08:25"));
    }
    @Test public void backupRejectsInvalidWeekAndSchedule(){
        var t=LocalDateTime.now();
        rejectPayload(List.of(new Entry("settings","program",t,t,"",Map.of("wake3","25:10"))));
        rejectPayload(List.of(new Entry("plan","week/"+t.toLocalDate(),t,t,"",Map.of("nights","12","habits","0","habit","","activity","1","sleep","480"))));
    }
    @Test public void metricSummaryAndEmptyReport() throws Exception {
        visitMore("Отчёт");assertFalse(has("Сохранить PDF"));app.onBackPressed();
        var d=LocalDate.now();
        insert(HealthReaderKt.dailyMetric(Trend.HYDRATION,d,1250,"test"),
            HealthReaderKt.dailyMetric(Trend.GAIN,d,0,"test"),
            HealthReaderKt.dailyMetric(Trend.ACTIVE,d,120.555,"test"),
            HealthReaderKt.dailyMetric(Trend.ENERGY,d,1980,"test"),
            HealthReaderKt.dailyMetric(Trend.DISTANCE,d,5.25,"test"));
        tap("Сегодня");tap("История");assertTrue(has("1250")&&has("120.56")&&has("1980")&&has("5.25"));
        visitMore("Источники данных");capture("hc_permissions");
        assertTrue(has("Безжировая масса")&&has("Набор высоты")&&has("Шаги"));
    }
    @Test @Config(qualifiers="ru-rRU-w320dp-h640dp-xhdpi")
    public void compactWeekAndReport() throws Exception {
        insert(night(0,480));
        tap("Неделя");tap("План недели");tap("Создать план");saveDialog();capture("small_goals");
        visitMore("Отчёт");capture("small_report");
    }
    @Test public void sessionImportDuplicateAndManualOverlap() {
        var a=Instant.now().minusSeconds(3600);
        var b=a.plusSeconds(1800);
        var meta=new Metadata.Builder().setId("workout1").setDataOrigin(new DataOrigin.Builder().setPackageName("local.demo").build()).build();
        var run=new ExerciseSessionRecord.Builder(meta,a,b,ExerciseSessionType.EXERCISE_SESSION_TYPE_RUNNING).build();
        assertNull(HealthReaderKt.convertSession(run,b.minusSeconds(1)));
        var imported=HealthReaderKt.convertSession(run,b);
        assertEquals("Бег",imported.getLabel());assertEquals("1800",imported.getFields().get("Duration (sec)"));
        insert(imported);insert(imported);
        var manual=new Entry("workout","own",imported.getStart(),imported.getEnd(),"Бег",Map.of("source","manual","Duration (sec)","1620"));
        insert(manual);assertEquals(2,all("workout").size());
        assertEquals(List.of(manual),InsightsKt.dailyWorkouts(all("workout")));
        visitMore("Источники данных");tap("Удалить локальные записи Health Connect");press(-1);
        assertEquals(List.of(manual),all("workout"));
    }
    @Test public void respPersonalAverageUsesSingleProvider() {
        for(int i=0;i<8;i++){
            var t=LocalDateTime.now().minusDays(i);
            insert(new Entry("cycle","hc/d"+i,t,t,"",Map.of("source","hc","origin","demo","Respiratory rate (rpm)",i==0?"16":"15")));
        }
        tap("Восстановление");assertTrue(has("Среднее за 7 дней")&&has("Разница со средним · +1,0"));
    }

    EditText pageInput(int i){return (EditText)labels(root).stream().filter(v->v instanceof EditText).toList().get(i);}
    @Test public void lifeThoughtDraftAndSave() throws Exception {
        quick("Мысль");pageInput(0).setText("Проверить идею завтра");
        app.onBackPressed();quick("Мысль");
        assertEquals("Проверить идею завтра",pageInput(0).getText().toString());
        capture("v2-thought");
        tap("Сохранить мысль");assertEquals(1,all("thought").size());
        assertTrue(has("Проверить идею завтра"));tap("Тихо");capture("v3-diary");
        pageInput(0).setText("несуществующий");tap("Найти");assertTrue(has("Ничего не найдено"));
    }
    @Test public void lifeMoneyAccountExpenseAndRefund() throws Exception {
        tap("Настройки");tap("Настройки денег");tap("Добавить счёт");
        inputs().get(0).setText("Основной");inputs().get(1).setText("1000");saveDialog();tap("Сегодня");tap("Деньги");
        tap("Добавить операцию");inputs().get(0).setText("150,50");inputs().get(1).setText("Еда");saveDialog();
        assertTrue(has("150,5 ₽"));
        assertEquals(1,all("money").size());capture("v2-money");
        tap("Сегодня");tap("Настройки");tap("Настройки денег");assertTrue(has("849,5 RUB"));tap("Бюджет на месяц");inputs().get(0).setText("500");saveDialog();tap("Сегодня");tap("Деньги");tap("Месяц");assertTrue(has("349,5 ₽"));
    }
    @Test public void lifeInvalidMoneyNotSaved(){
        quick("Расход или доход");tap("Добавить счёт");inputs().get(0).setText("Счёт");saveDialog();tap("Сегодня");tap("Деньги");
        tap("Добавить операцию");inputs().get(0).setText("0");press(-1);
        assertTrue(modal().isShowing());assertTrue(all("money").isEmpty());press(-2);
    }
    @Test public void lifeExercisePauseAndSkip() throws Exception {
        tap("Утро");tap("Утренняя зарядка");tap("3 минуты");capture("v2-exercise");
        tap("Начать");waitSec(2);tap("Пауза");
        for(int i=0;i<6;i++)tap("Пропустить упражнение");
        assertTrue(has("Комплекс завершён"));tap("Сохранить зарядку");
        assertEquals(1,all("exercise").size());
    }
    @Test public void lifeTimePickerValidation(){
        tap("Настройки");tap("Режим и мантры");tap("Изменить план сна");
        AlertDialog plan=modal();
        controls().stream().filter(v->v.getText().toString().startsWith("Подъём ·")).findFirst().orElseThrow().performClick();idle();
        inputs().get(0).setText("25");inputs().get(1).setText("75");press(-1);
        assertTrue(modal().isShowing());inputs().get(0).setText("5");inputs().get(1).setText("0");saveDialog();
        assertTrue(plan.isShowing());plan.getButton(-2).performClick();
    }
    @Test public void lifeTensionAndPrivacy() throws Exception {
        quick("Самочувствие");tap("3 · Умеренно");
        assertEquals(1,all("tension").size());assertTrue(has("Напряжение 3/5"));
        tap("Сегодня");tap("Настройки");tap("Виджеты");assertTrue(has("Разрешить личные суммы на виджете"));capture("v2-widgets");
    }

    @Test public void lifePlannedPaymentDoesNotDebit(){
        tap("Настройки");tap("Настройки денег");tap("Запланировать платёж");
        inputs().get(0).setText("Интернет");inputs().get(1).setText("500");saveDialog();
        assertEquals(1,all("bill").size());assertTrue(all("money").isEmpty());assertTrue(has("Интернет"));
    }
    @Test public void lifeWidgetDeepLink(){
        app.onNewIntent(new Intent(app,RitmActivity.class).putExtra("open","Новая мысль"));
        assertTrue(has("Сохранить мысль"));
        app.onNewIntent(new Intent(app,RitmActivity.class).putExtra("open","Деньги"));
        assertTrue(has("Расходы за период"));
    }
    Entry purchase(String name,String category,long amount,String type,int hour){
        var t=LocalDate.now().atTime(hour,15);
        return new Entry("money",name,t,t,name,Map.of("type",type,"account","card","currency","RUB","category",category,"amount",Long.toString(amount),"to",type.equals("transfer")?"other":""));
    }
    void seedJourney(){
        var d=LocalDate.now();var t=d.atTime(8,30);
        for(int i=0;i<14;i++)if(i!=3)insert(night(i,470-(i*37)%85));
        insert(new Entry("settings","program",t,t,"",Map.of("phaseOverride",d+"|DAY","dailyBudgetRUB","180000")),
            new Entry("cycle","sample",t,t,"",Map.of("Recovery score %","84","Steps","6420")),
            new Entry("account","card",t,t,"Карта",Map.of("currency","RUB","amount","300000","type","Карта")),
            new Entry("account","other",t,t,"Наличные",Map.of("currency","RUB","amount","0","type","Наличные")),
            new Entry("thought","idea",t,t,"После прогулки легче сосредоточиться",Map.of("tags","прогулка, внимание","decision","Выйти на прогулку после обеда")),
            new Entry("tension","check",t,t,"Самооценка",Map.of("score","2")),
            purchase("Обед","Кафе",48000,"expense",12),purchase("Метро","Транспорт",12000,"expense",8),
            purchase("Магазин","Продукты",74000,"expense",15),purchase("Сдача","Продукты",4000,"refund",16),
            purchase("Снятие","Банкомат",70000,"transfer",10));
        tap("Неделя");tap("Сегодня");
    }
    @Test public void journeyHomeHistoryWeekAndCategory() throws Exception{
        seedJourney();capture("v3-day");
        assertTrue(has("1300 ₽")&&has("Осталось 500 ₽")&&has("После прогулки"));
        tap("Деньги");capture("v3-money");assertFalse(has("Добавить счёт"));
        tap("Продукты");assertTrue(has("Магазин")&&has("Сдача"));assertFalse(has("Метро"));
        tap("История");assertTrue(has("Расходы · 1300 ₽"));capture("v3-history");
        tap("Мысли");assertTrue(has("После прогулки"));assertFalse(has("Магазин"));
        tap("Неделя");assertTrue(has("1300 ₽")&&has("Мысли · 1"));capture("v3-week");
        tap("Тренды");capture("v3-trend");assertTrue(has("Цель · 8 ч"));assertFalse(has("470 мин"));
    }
    @Test public void journeyPhaseAndReview() throws Exception{
        seedJourney();
        for(String phase:List.of("Утро","Перед сном","Вечер")){
            tap("Настройки");tap("Период дня");panel(phase);
            capture("v3-"+(phase.equals("Утро")?"morning":phase.equals("Вечер")?"evening":"bed"));
        }
        tap("Вечерний обзор");tap("Дальше");assertTrue(has("1300 ₽"));tap("Дальше");
        pageInput(0).setText("Утром прочитать главу");tap("Завершить день");assertTrue(has("День подведён"));
        tap("Посмотреть итог");tap("Дальше");tap("Дальше");tap("Завершить день");assertEquals(1,all("reflection").size());
    }
    @Test public void journeyPastDate(){
        tap("История");tap("День назад");quick("Мысль");pageInput(0).setText("Вчерашняя идея");tap("Сохранить мысль");
        assertTrue(has("Вчерашняя идея"));assertEquals(LocalDate.now().minusDays(1),all("thought").get(0).getEnd().toLocalDate());
        tap("Вернуться к текущему дню");assertFalse(has("Вчерашняя идея"));
    }
    @Test public void journeyQuickMoneyAndPrivacy(){
        seedJourney();quick("Расход или доход");inputs().get(0).setText("29,90");inputs().get(1).setText("Продукты");saveDialog();
        assertTrue(has("1329,9 ₽"));tap("История");assertTrue(has("1329,9 ₽"));tap("Неделя");assertTrue(has("1329,9 ₽"));
        tap("Сегодня");tap("Настройки");tap("Скрыть деньги");tap("Скрыть дневник");tap("Сегодня");
        assertFalse(has("1329,9 ₽")||has("Тихо")||has("Магазин")||has("После прогулки"));
        tap("Неделя");assertFalse(has("1329,9 ₽")||has("Мысли ·"));assertEquals(6,all("money").size());
    }
    @Test public void journeyRitualResume(){
        tap("Утро");tap("Режим и мантры");tap("Добавить мантры");inputs().get(0).setText("Первый шаг\nВторой шаг");saveDialog();
        app.onBackPressed();tap("Читать мантры");tap("Отметить вручную");tap("Выйти из чтения");
        controller.recreate();app=controller.get();root=app.getWindow().getDecorView();idle();
        tap("Продолжить чтение · 2 из 2");assertTrue(has("Второй шаг"));tap("Отметить вручную");
        assertEquals(1,all("ritual").size());tap("К зарядке");assertTrue(has("3 минуты"));
    }
    @Test public void journeyWeeklyStepAndWidget(){
        tap("Неделя");tap("Выбрать следующий шаг");inputs().get(0).setText("Больше гулял");inputs().get(1).setText("Гулять после обеда");saveDialog();
        assertTrue(has("Больше гулял")&&has("Гулять после обеда"));
        tap("План недели");tap("Создать план");saveDialog();
        try(LocalHistory db=new LocalHistory(app)){assertTrue(OverviewWidgetKt.weekWidgetText(db,LocalDate.now()).contains("из"));}
        tap("Сегодня");app.onNewIntent(new Intent(app,RitmActivity.class).putExtra("open","Неделя"));assertTrue(has("План недели"));
    }
    void awaitScore(String value)throws Exception{
        for(int i=0;i<200 && !has(value);i++){Thread.sleep(10);idle();}
        idle();assertTrue("Нет "+value,has(value));
    }
    void bodySeed(){
        seedJourney();
        var d=LocalDate.now();
        var t=d.atTime(8,0);
        insert(new Entry("settings","program",t,t,"",Map.of("phaseOverride",d+"|MORNING","maxPulse","200","dailyBudgetRUB","180000")));
        for(int i=0;i<18;i++){
            var reading=t.minusDays(i);
            insert(new Entry("cycle","hc/a"+i,reading,reading,"",Map.of("source","hc","origin","test.synthetic","Heart rate variability (ms)",""+(i==0?64:55+i%5),"Resting heart rate (bpm)",""+(i==0?56:60-i%3))));
            var start=reading.withHour(10);
            int seconds=1800+300*(i%3);
            insert(new Entry("workout","sample/"+i,start,start.plusSeconds(seconds),"Прогулка",Map.of("HR max setting","200","HR observations",""+seconds,"Zone 2 (sec)","1200","Zone 3 (sec)",""+(seconds-1200),"Duration (sec)",""+seconds,"source","manual")));
        }
        tap("История");tap("Сегодня");
    }
    @Test public void indicesAndMorning() throws Exception{
        bodySeed();awaitScore("Восстановление Ритма");assertTrue(has("7 ч 50 мин"));capture("v31-morning");
        tap("Восстановление");awaitScore("Восстановление Ритма · из 100");assertTrue(has("64,0 мс")&&has(RitmLab.available()?"12 из 28":"17 из 28"));capture("v31-recovery");
        tap("Как считается оценка");assertTrue(dialogHas("сон даёт до 30"));press(-1);
        app.onBackPressed();tap("Нагрузка");awaitScore("Нагрузка Ритма · из 21");
        assertTrue(has("30 мин")&&has("Зона 2")&&has("Зона 3"));capture("v31-load");
        tap("Сегодня");tap("Настройки");tap("Период дня");panel("День");awaitScore("из 100");capture("v31-day");
        tap("Неделя");awaitScore("Восстановление  ·");capture("v31-week");
    }
    @Test public void indexMissingAndReady()throws Exception{
        tap("Восстановление");awaitScore("Пока нет оценки");assertTrue(has("Нет пары HRV"));capture("v31-empty");
        tap("Сегодня");tap("Нагрузка");awaitScore("Нагрузка пока неизвестна");tap("Настроить максимум пульса");inputs().get(0).setText("999");press(-1);
        assertTrue(modal().isShowing());inputs().get(0).setText("185");saveDialog();awaitScore("185 уд/мин");
        assertFalse(has("Нагрузка Ритма · из 21"));
        var t=LocalDate.now().atTime(10,0);
        for(int i=0;i<4;i++){var start=t.plusMinutes(i);insert(new Entry("pulse","ble/a"+i,start,start.plusSeconds(55),"",Map.of("source","ble","avg","154","ms","55000")));}
        tap("Сегодня");tap("Нагрузка");awaitScore("Нагрузка Ритма · из 21");assertTrue(has("Зона 4")&&has("Bluetooth"));
    }
    @Test public void indexPrivacyAndDeletion()throws Exception{
        bodySeed();awaitScore("Восстановление Ритма");tap("Настройки");tap("Настроить главную");inside("Скрыть показатели на главной и в виджете");saveDialog();idle();
        assertFalse(has("98%")||has("из 100")||has("84%")||has("из 21"));
        try(var db=new LocalHistory(app)){
            var b=new HeartBuckets();var date=LocalDate.now();
            for(int i=0;i<60;i++)b.add("sample",date.atTime(5,0,i),120);
            db.save(b.entries());
            assertEquals(1,db.list("pulseDay",1).size());
            assertNotNull(db.bodyDays(date,1).get(0).getRecovery().getScore());
            db.removeHealth();
            assertTrue(db.list("pulseDay",1).isEmpty());
            assertNull(db.bodyDays(date,1).get(0).getRecovery().getScore());
        }
    }
    @Test public void indexHistoryAndSleep()throws Exception{
        bodySeed();tap("История");tap("День назад");awaitScore("из 100");capture("v31-history");
        tap("Сон");awaitScore(RitmLab.available()?"Сон и режим":"Доля цели сна");assertTrue(has("7 ч 13 мин"));capture("v31-sleep");
        app.onBackPressed();assertTrue(has("Вернуться к текущему дню"));tap("Восстановление");
        awaitScore("Восстановление Ритма · из 100");assertTrue(has("56,0 мс"));
        controller.recreate();app=controller.get();root=app.getWindow().getDecorView();idle();
        awaitScore("56,0 мс");
    }
    @Test public void indexBackupRoundTrip()throws Exception{
        var b=new HeartBuckets();var date=LocalDate.now();
        for(int i=0;i<60;i++)b.add("test",date.atTime(10,0,i),148);
        var data=new ByteArrayOutputStream();var pass="testpassword".toCharArray();
        Backup.INSTANCE.write(data,pass,b.entries());
        var saved=Backup.INSTANCE.read(new ByteArrayInputStream(data.toByteArray()),pass);
        assertEquals(b.entries(),saved);
    }
    @Test public void bleFromRealRecorderToWidget() throws Exception{
        var now=LocalDate.now();
        var rows=new ArrayList<Entry>();
        for(int i=0;i<8;i++){
            var day=now.minusDays(i);
            var first=day.atTime(3,30);
            rows.add(new Entry("sleep","n"+day,first,first.plusHours(1),"false",Map.of("source","manual","Asleep duration (min)","60")));
            for(int m=0;m<35;m++){
                var rec=new HeartRecorder();
                var at=first.plusMinutes(m);
                for(int second=0;second<54;second++)rec.sample(at.plusSeconds(second),second*1000L,60,List.of(second%2==0?1000:1040));
                rows.add(rec.flush());
            }
        }
        try(var db=new LocalHistory(app)){
            db.save(rows);
            var day=db.bodyDays(now,1).get(0);
            assertEquals("ble",day.getRecovery().getSource());
            assertTrue(day.getRecovery().getScore()!=null);
            assertTrue(OverviewWidgetKt.bodyWidgetText(day,"Восстановление").contains("из 100"));
            assertEquals(Integer.valueOf(60),day.getSleep());
            Integer expected=day.getEstimates().getSleep();
            if(expected==null)expected=13;
            assertEquals(expected,day.getSleepScore());
            assertTrue(OverviewWidgetKt.bodyWidgetText(day,"Состояние").contains("Сон "+expected+"%"));
            assertTrue(OverviewWidgetKt.bodyWidgetText(day,"Нагрузка").contains("Задать максимум"));
        }
        tap("Восстановление");awaitScore("35 мин с интервалами");assertTrue(has("40,0 мс"));
    }
    @Test public void sparsePulseIsNotAFullDay(){
        var b=new HeartBuckets();var date=LocalDate.now();var t=date.atTime(9,0);
        for(int i=0;i<180;i++)b.add("test",t.plusSeconds(i*20),160);
        try(var db=new LocalHistory(app)){
            db.save(b.entries());
            db.save(List.of(new Entry("settings","program",t,t,"",Map.of("maxPulse","190"))));
            assertNull(db.bodyDays(date,1).get(0).getLoad().getScore());
        }
    }
    @Test public void unifiedIndices() throws Exception {
        bodySeed();
        tap("Восстановление");
        awaitScore("Восстановление Ритма · из 100");
        assertTrue(has(RitmLab.available()?"Ночей со всеми данными":"Личная база"));
        assertFalse(has("Пробная оценка"));
        capture("v32-recovery");
        app.onBackPressed(); tap("Нагрузка"); awaitScore("Нагрузка Ритма · из 21");
        assertTrue(has("По времени в пульсовых зонах"));
        tap("История");tap("День назад");awaitScore("из 100");
        tap("Сон"); awaitScore(RitmLab.available()?"Сон и режим":"Доля цели сна");
        assertFalse(has("Пробная оценка"));
        capture("v32-sleep");
    }
    @Test public void missingSleepNoRecovery() throws Exception {
        tap("Восстановление"); awaitScore("Добавьте основной сон");
        assertTrue(has("Пока нет оценки"));
    }
}
