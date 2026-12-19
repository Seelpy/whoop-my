package local.wearable.tracker;
import java.util.*;
import static local.wearable.tracker.Signals.*;
public final class SignalTest {
    static int checks;
    static void check(boolean value){checks++;if(!value)throw new AssertionError("check "+checks);}
    static byte[] b(int...v){byte[] data=new byte[v.length];for(int i=0;i<v.length;i++)data[i]=(byte)v[i];return data;}
    public static void main(String[] args) {
        Reading a=decode(b(31,4,1,34,1,0,4,0,2));
        check(a.bpm==260 && a.contact);check(a.energyKj==290);check(a.intervals.equals(Arrays.asList(1000,500)));
        check(decode(b(0,80)).contact==null);check(!decode(b(4,80)).contact);
        check(decode(b(16,80,0,4,0,0,0,4)).intervals.isEmpty());
        for(byte[] bad:new byte[][]{b(),b(1),b(1,60),b(8,90,1),b(16,72),b(16,64,0),b(0,88,0)})check(decode(bad)==null);
        check(battery(b(0))==0 && battery(b(100))==100);check(battery(b(101))==null && battery(b())==null);
        check(decode(b(8,61,255,255)).energyKj==65535);
        Random rnd=new Random(91);
        for(int i=0;i<10000;i++){byte[] packet=new byte[rnd.nextInt(48)];rnd.nextBytes(packet);decode(packet);}
        Day d=new Day(60,200);
        check(d.dose()==null);
        for(int i=0;i<5;i++)d.add(i,60,60,true);
        check(d.experimentalScore()==0);
        d.add(1,150,60,false);check(d.experimentalScore()==0 && d.seconds()==300);
        d.add(1420,190,60,true);check(d.seconds()==360 && d.experimentalScore()>0);
        d.add(1440,90,60,true);d.add(100,300,60,true);check(d.seconds()==360);
        Day invalid=new Day(80,80);
        for(int i=0;i<9;i++)invalid.add(i,95,60,true);
        check(invalid.dose()==null);
        List<RitmLab.Night> rows=new ArrayList<>();
        for(int i=0;i<7;i++)rows.add(new RitmLab.Night(i,1435,440,420,445,60,55,"ble"));
        RitmLab.Night now=new RitmLab.Night(7,4,440,420,436,62,55,"ble");
        boolean personal=RitmLab.available();
        if(args.length>0)check(personal==args[0].equals("personal"));
        check((RitmLab.evaluate(now,rows).recovery!=null)==personal);
        check(RitmLab.evaluate(now,rows.subList(1,7)).recovery==null);
        rows.add(now);rows.add(now);rows.add(new RitmLab.Night(8,4,440,420,436,90,60,"ble"));
        check(RitmLab.evaluate(now,rows).pairs==(personal?7:0));
        check(RitmLab.evaluate(new RitmLab.Night(7,4,440,420,436,62,55,"hc"),rows).recovery==null);
        check(RitmLab.evaluate(new RitmLab.Night(7,4,440,420,399,62,55,"ble"),rows).sleep==null);
        check(RitmLab.evaluate(new RitmLab.Night(7,4,440,420,436,Double.NaN,55,"ble"),rows).recovery==null);
        check(RitmLab.evaluate(new RitmLab.Night(45,4,440,420,436,62,55,"ble"),rows).sleep==null);
        check(RitmLab.bonus(17)==51);check(RitmLab.need(480,17,40,60)==511);
        check(RitmLab.nextDebt(550,100,true)==127.8 && RitmLab.nextDebt(430,450,false)==0);
        check(new RitmLab.Sessions().estimate(false,0,0,0)==null);
        check(new RitmLab.Sessions().estimate(true,0,0,24)==null);
        Overnight window=new Overnight(60);
        for(int i=0;i<29;i++) window.record(i,60,62,40,false);
        window.record(29,44,90,120,true);
        window.record(60,60,92,60,true);
        check(window.result()==null);
        for(int i=29;i<60;i++)window.record(i,60,52,70,true);
        window.record(40,46,100,200,false);
        check(window.result().minutes==60);
        check(window.result().pulse<57 && window.result().hrv>55);
        Overnight missing=new Overnight(400);
        for(int i=0;i<60;i++)missing.record(i,60,60,65,true);
        check(missing.result()==null);
        System.out.println(checks+" synthetic checks and 10000 generated BLE packets passed");
    }
}
