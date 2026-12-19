package local.wearable.tracker;

import java.util.*;

/** Standard Bluetooth heart rate and battery only. No vendor command or pairing secrets. */
public final class Signals {
    private Signals() {}
    public static final class Reading {
        public final int bpm;
        public final Boolean contact;
        public final Integer energyKj;
        public final List<Integer> intervals;
        Reading(int bpm, Boolean contact, Integer energy, List<Integer> intervals) {
            this.bpm=bpm; this.contact=contact; this.energyKj=energy;
            this.intervals=Collections.unmodifiableList(intervals);
        }
    }
    private static int word(byte[] b,int i) {return (b[i]&255)|((b[i+1]&255)<<8);}
    public static Reading decode(byte[] b) {
        if(b==null || b.length<2) return null;
        int flags=b[0]&255, i=(flags&1)==0?2:3;
        if (i>b.length) return null;
        int bpm=i==2?b[1]&255:word(b,1);
        Boolean contact=(flags&4)==0?null:Boolean.valueOf((flags&2)!=0);
        Integer energy=null;
        if ((flags&8)!=0) {
            if(i+2>b.length)return null;
            energy=word(b,i); i+=2;
        }
        List<Integer> intervals=new ArrayList<>();
        if ((flags&16)!=0) {
            if (i==b.length || (b.length-i)%2!=0)return null;
            for (;i<b.length;i+=2) {
                int rr=word(b,i);
                // Invalid RR breaks the chain. Do not join the beats on either side.
                if (rr==0) {intervals.clear();break;}
                intervals.add((rr*1000+512)/1024);
            }
        } else if (i!=b.length) return null;
        return new Reading(bpm,contact,energy,intervals);
    }
    public static Integer battery(byte[] b) {
        return b!=null && b.length==1 && (b[0]&255)<=100 ? Integer.valueOf(b[0]&255) : null;
    }
    /** HRR dose before transformation. Times are measured seconds, never inferred in gaps. */
    public static final class Day {
        private final int rest,max;
        private final Map<Integer,int[]> slots=new TreeMap<>();
        public Day(int rest,int max) { this.rest=rest; this.max=max; }
        public void add(int minute,int bpm,int seconds,boolean ble) {
            if(minute<0 || minute>=1440 || seconds<=0 || seconds>60 || bpm<25 || bpm>250)return;
            int[] prev=slots.get(minute);
            int priority=ble?1:0;
            if(prev==null || priority>prev[2] || (priority==prev[2] && seconds>prev[1]))
                slots.put(minute,new int[]{bpm,seconds,priority});
        }
        public int seconds() {
            int n=0; for(int[] s:slots.values())n+=s[1]; return n;
        }
        public Double dose() {
            if(rest<25 || rest>180 || max<=rest || max>250 || seconds()<300) return null;
            double d=0;
            for(int[] s:slots.values()) {
                double frac=Math.min(1,Math.max(0,(s[0]-rest)/(double)(max-rest)));
                d+=s[1]/60.0*frac*Math.exp(1.92*frac);
            }
            return d;
        }
        /** Independent approximation for continuous pulse, not a vendor formula. */
        public Double experimentalScore() {
            Double dose=dose();
            return dose==null?null:Math.round(210*(1-Math.exp(-dose/150)))/10.0;
        }
    }
}
