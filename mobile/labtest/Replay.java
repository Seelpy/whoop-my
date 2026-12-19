package local.wearable.tracker;
import java.util.*;
import java.io.*;
public final class Replay {
    public static void main(String[] args) throws Exception {
        if (!RitmLab.available()) throw new AssertionError("parameters");
        List<RitmLab.Night> past=new ArrayList<>();
        BufferedReader input=new BufferedReader(new InputStreamReader(System.in,"UTF-8"));
        String line;
        RitmLab.Sessions sessions=new RitmLab.Sessions();
        while ((line=input.readLine())!=null) {
            String[] parts=line.split(",");
            double[] v=new double[parts.length];
            for(int i=0;i<v.length;i++) v[i]=Double.parseDouble(parts[i]);
            if(v.length==8) {
                sessions.add(v[0],v[1],v[2],Arrays.copyOfRange(v,3,8));
                continue;
            }
            RitmLab.Night n=v[1]<0?null:new RitmLab.Night((long)v[0],(int)v[1],(int)v[2],
                (int)v[3],(int)v[4],v[5],v[6],"archive");
            RitmLab.Result r=RitmLab.evaluate(n,past);
            System.out.println(r.sleep+","+r.recovery+","+sessions.estimate(false,0,0,0)+","+
                sessions.estimate(true,v[7],v[8],v[9]));
            if(n!=null) past.add(n);
            sessions=new RitmLab.Sessions();
        }
    }
}
