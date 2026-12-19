package local.wearable.tracker;

import java.util.TreeMap;

/** Experimental weighted minute aggregates. Only for observed RR measurements. */
public final class Overnight {
    private final int length;
    private final TreeMap<Integer,double[]> minutes = new TreeMap<>();
    public Overnight(int length) { this.length=length; }
    public void record(int offset, int seconds, double bpm, double rmssd, boolean deep) {
        if (offset<0 || offset>=length || length>1440 || seconds<45 || seconds>60 ||
            !(bpm>=25 && bpm<=200 && rmssd>0 && rmssd<=500)) return;
        double[] old=minutes.get(offset);
        if (old==null || old[0]<seconds) minutes.put(offset,new double[]{seconds,bpm,rmssd,deep?1:0});
    }
    public static final class Pair {
        public final double pulse, hrv;
        public final int minutes;
        Pair(double pulse,double hrv,int n) {this.pulse=pulse;this.hrv=hrv;minutes=n;}
    }
    public Pair result() {
        if (minutes.size()<30 || minutes.size()*2<length) return null;
        double total=0, pulse=0, hrv=0;
        for (int offset:minutes.keySet()) {
            double[] m=minutes.get(offset);
            double weight=m[0]*(1+.5*offset/length)*(1+.5*m[3]);
            pulse+=m[1]*weight;hrv+=m[2]*weight;total+=weight;
        }
        return new Pair(pulse/total,hrv/total,minutes.size());
    }
}
