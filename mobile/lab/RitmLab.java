package local.wearable.tracker;

import java.io.*;
import java.util.*;
import java.util.zip.InflaterInputStream;

/** Private, on-device score evaluation. No network, storage or clock dependencies. */
public final class RitmLab {
    private RitmLab() {}
    private static final class Tree {
        final int[] left, right, feature;
        final double[] split;
        Tree(DataInputStream in) throws IOException {
            int n = in.readUnsignedShort();
            left = new int[n]; right = new int[n]; feature = new int[n]; split = new double[n];
            for (int i = 0; i < n; i++) {
                left[i] = in.readShort(); right[i] = in.readShort();
                feature[i] = in.readShort(); split[i] = in.readDouble();
            }
        }
        double eval(double[] x) {
            int i = 0;
            while (left[i] >= 0) i = (float)x[feature[i]] <= split[i] ? left[i] : right[i];
            return split[i];
        }
    }
    private static final class Model {
        final String[] fields;
        final double[] fill, center, scale, coef;
        final double offset, factor;
        final Tree[] trees;
        Model(DataInputStream in) throws IOException {
            offset = in.readDouble(); factor = in.readDouble();
            int n = in.readUnsignedShort();
            fields = new String[n]; fill = new double[n]; center = new double[n];
            scale = new double[n]; coef = new double[n];
            for (int i = 0; i < n; i++) {
                fields[i] = in.readUTF(); fill[i] = in.readDouble();
                center[i] = in.readDouble(); scale[i] = in.readDouble(); coef[i] = in.readDouble();
            }
            trees = new Tree[in.readUnsignedShort()];
            for (int i = 0; i < trees.length; i++) trees[i] = new Tree(in);
        }
        double score(Map<String, Double> f) {
            double[] x = new double[fields.length];
            double result = offset;
            for (int i = 0; i < x.length; i++) {
                Double y = f.get(fields[i]);
                x[i] = y == null || !Double.isFinite(y) ? fill[i] : y;
                if (trees.length == 0) result += (x[i]-center[i])/scale[i]*coef[i];
            }
            for (Tree t: trees) result += factor*t.eval(x);
            return trees.length == 0 ? Math.round(Math.min(21,Math.max(0,result))*10)/10.0 :
                Math.round(Math.min(100,Math.max(0,result)));
        }
    }
    private static Map<String,Model> load() {
        Map<String,Model> models = new HashMap<>();
        String encoded = ModelData.bytes();
        if (encoded.isEmpty()) return models;
        try (DataInputStream in = new DataInputStream(new InflaterInputStream(
                new ByteArrayInputStream(Base64.getDecoder().decode(encoded))))) {
            if (in.readInt() != 0x52495431) throw new IOException();
            for (int i = 0; i < 4; i++) models.put(in.readUTF(), new Model(in));
            if (in.read() != -1) throw new IOException();
            return models;
        } catch (IOException | IllegalArgumentException e) {
            return Collections.emptyMap();
        }
    }
    private static final Map<String,Model> models = load();
    public static boolean available() { return models.size()==4; }

    public static final class Night {
        final long day;
        final int bed, wake, asleep, inBed;
        final double hrv, rest;
        final String origin;
        public Night(long day, int bed, int wake, int asleep, int inBed, double hrv, double rest, String origin) {
            this.day=day; this.bed=bed; this.wake=wake; this.asleep=asleep; this.inBed=inBed;
            this.hrv=hrv; this.rest=rest; this.origin=origin;
        }
        boolean valid() { return asleep > 0 && asleep <= 1440 && inBed >= asleep && inBed <=1440 &&
            bed >= 0 && bed < 1440 && wake >= 0 && wake < 1440; }
        boolean pair() { return hrv > 0 && hrv <= 500 && rest >= 25 && rest <= 200 &&
            origin != null && !origin.isEmpty(); }
    }
    // Windows use wake dates. Never blend resting HR from one device with HRV from another.
    private static double median(List<Double> values) {
        Collections.sort(values);
        int n = values.size();
        return (values.get(n/2)+values.get((n-1)/2))*.5;
    }
    private static void deviations(Map<String,Double> f, String key, int days, double now, List<Double> h) {
        if (h.isEmpty()) return;
        double mid = median(h);
        f.put(key+days, now-mid);
        if (days==28) {
            f.put(key+"ratio", now/mid);
            double sum=0, ss=0;
            for(double v:h) sum+=v;
            double mean=sum/h.size();
            for(double v:h) ss+=(v-mean)*(v-mean);
            f.put(key+"z",(now-mean)/Math.max(.01,Math.sqrt(ss/(h.size()-1))));
        }
    }
    private static int diff(int a, int b) {
        int d=Math.abs(a-b);
        return Math.min(360,Math.min(d,1440-d));
    }
    private static double spread(List<Night> rows,boolean bed) {
        double c=0,s=0;
        int first=Math.max(0,rows.size()-4);
        for (int i=first;i<rows.size();i++) {
            Night r=rows.get(i);
            double angle=(bed?r.bed:r.wake)*Math.PI/720;
            c+=Math.cos(angle); s+=Math.sin(angle);
        }
        return Math.hypot(c,s)/(rows.size()-first);
    }
    public static final class Result {
        public final Integer sleep, recovery;
        public final int pairs;
        Result(Integer sleep,Integer recovery,int pairs) {
            this.sleep=sleep; this.recovery=recovery; this.pairs=pairs;
        }
    }
    public static Result evaluate(Night today,List<Night> history) {
        if (!available() || today==null || !today.valid()) return new Result(null,null,0);
        TreeMap<Long,Night> past=new TreeMap<>();
        for (Night n:history) if(n.valid() && n.day<today.day && n.day>=today.day-28) past.put(n.day,n);
        Map<String,Double> f=new HashMap<>();
        f.put("mins",(double)today.asleep); f.put("sat",Math.min(today.asleep/480.0,1));
        f.put("inbed",(double)today.inBed); f.put("eff",100.0*today.asleep/today.inBed);
        f.put("awake",(double)today.inBed-today.asleep);
        int pairs=0;
        for(int days:new int[]{4,7,14,28}) {
            double bed=0,wake=0,total=0,debt=0;
            List<Double> hrvs=new ArrayList<>(), rests=new ArrayList<>();
            int count=0;
            for (Night n:past.tailMap(today.day-days).values()) {
                bed+=diff(n.bed,today.bed); wake+=diff(n.wake,today.wake);
                total+=n.asleep; debt+=Math.max(480-n.asleep,0); count++;
                if (today.pair() && n.pair() && today.origin.equals(n.origin)) {
                    hrvs.add(n.hrv); rests.add(n.rest);
                }
            }
            if (count>0 && days<=7) {
                f.put("bed"+days,bed/count); f.put("wake"+days,wake/count);
                f.put("prior"+days,total/count); f.put("debt"+days,debt/count);
            }
            if (days==28) pairs=hrvs.size();
            if (days>=7) {
                deviations(f,"hrv",days,today.hrv,hrvs);
                deviations(f,"pulse",days,today.rest,rests);
            }
        }
        List<Night> nights=new ArrayList<>(past.values()); nights.add(today);
        f.put("spreadwake",spread(nights,false)); f.put("spreadbed",spread(nights,true));
        Integer sleep = past.size()>=3 ? (int)models.get("sleep").score(f) : null;
        Integer recovery=null;
        if (pairs>=7 && today.pair()) {
            f.put("hrv",today.hrv); f.put("hrvlog",Math.log(today.hrv)); f.put("pulse",today.rest);
            recovery=(int)models.get("recovery").score(f);
        }
        return new Result(sleep,recovery,pairs);
    }
    public static double bonus(double strain) {
        if (!(strain>=0 && strain<=21)) throw new IllegalArgumentException("strain");
        return 102.0/(1+Math.exp((17-strain)/3.5));
    }
    public static double nextDebt(double need, double asleep, boolean longRem) {
        if (!(need>0 && need<=1440 && asleep>0 && asleep<=1440)) throw new IllegalArgumentException();
        return Math.min(127.8,Math.max(0,need-asleep)*(longRem?9.0/14:.5));
    }
    public static double need(double base,double strain,double debt,double nap) {
        if (!(base>0 && base<=1440 && debt>=0 && debt<=128 && nap>=0 && nap<1440))
            throw new IllegalArgumentException();
        return Math.max(0,base+bonus(strain)+debt-nap);
    }

    /** Session features are summed before scaling, never add transformed session scores. */
    public static final class Sessions {
        private int count;
        private final double[] zone = new double[5];
        private double duration,peak,weighted;
        public void add(double minutes,double average,double maximum,double[] zones) {
            if (!(minutes>0 && minutes<=1440 && average>=25 && maximum>=average && maximum<=250)
                || zones.length!=5) throw new IllegalArgumentException();
            double sum=0;
            for(double z:zones) { if (!(z>=0)) throw new IllegalArgumentException(); sum+=z; }
            if (sum>minutes*1.05+1) throw new IllegalArgumentException();
            for(int i=0;i<5;i++) zone[i]+=zones[i];
            duration+=minutes; peak=Math.max(peak,maximum); weighted+=minutes*average; count++;
        }
        public Double estimate(boolean closed,double mean,double max,double hours) {
            if (!available() || (!closed && count==0)) return null;
            Map<String,Double> f=new HashMap<>();
            double dose=0,avg=count==0?0:weighted/duration;
            for(int i=0;i<5;i++) { f.put("z"+(i+1),zone[i]); dose+=zone[i]*(i+1); }
            f.put("hard",zone[2]+zone[3]+zone[4]); f.put("total",duration);
            f.put("events",(double)count); f.put("dose",dose);
            f.put("logdose",Math.log1p(dose)); f.put("logtime",Math.log1p(duration));
            f.put("sqrtDose",Math.sqrt(dose)); f.put("sqrtTime",Math.sqrt(duration));
            f.put("peak",peak); f.put("sessionAvg",avg); f.put("effort",Math.max(0,avg-85)*duration);
            if (closed) {
                if (!(mean>=25 && max>=mean && max<=250 && hours>0 && hours<=72)) return null;
                f.put("meanhr",mean); f.put("maxhr",max); f.put("hours",hours);
                f.put("dayPeak",max-mean); f.put("ctrMax",Math.max(max-115,0));
            }
            return models.get(closed?"daily":"workout").score(f);
        }
    }
}
