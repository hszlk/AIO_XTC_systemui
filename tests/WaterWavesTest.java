package com.android.systemui.qs;

/** Behavioral checks of a reflecting tank, independent of the Android renderer. */
public class WaterWavesTest {
    static int checks;
    static void check(boolean ok, String message) {
        checks++;
        if (!ok) throw new AssertionError(message);
    }
    static float peak(WaterWaves w) {
        float p=0;
        for(int i=0;i<=512;i++) p=Math.max(p,Math.abs(w.sample(i/512f)));
        return p;
    }
    static float mean(WaterWaves w) {
        double sum=0;
        for(int i=0;i<=2048;i++) sum+=(i==0||i==2048?.5:1)*w.sample(i/2048f);
        return (float)(sum/2048);
    }
    static double roughness(WaterWaves w, int start, int end) {
        double sum=0;
        for(int i=start;i<=end;i++) { double d=w.slope(i/128f);sum+=d*d; }
        return sum;
    }
    public static void main(String[] args) {
        WaterWaves small=new WaterWaves(), big=new WaterWaves();
        small.step(0);big.step(0);small.kick(.12f,.08f);big.kick(.12f,.5f);
        float early=0,late=0;
        double farFirst=0,returnLater=0;
        for(int frame=1;frame<=400;frame++) {
            int ms=frame*20;small.step(ms);big.step(ms);
            float p=peak(big);
            check(Float.isFinite(p)&&p<1.0f,"finite and bounded wave");
            check(Math.abs(mean(big))<.000002f,"wave volume unchanged");
            check(Math.abs(big.slope(0))<.00001f && Math.abs(big.slope(1))<.0001f,"reflecting wall slopes");
            if(ms<=300)early=Math.max(early,p);
            if(ms>=6000)late=Math.max(late,p);
            if(ms>=450&&ms<=800)farFirst=Math.max(farFirst,roughness(big,96,128));
            if(ms>=1100&&ms<=1600)returnLater=Math.max(returnLater,roughness(big,20,60));
            if(ms<=600)check(peak(small)<p*.20f,"gentle wave is proportional and small");
        }
        check(early>.005f,"visible impulse grows into a wave");
        check(late<early*.012f,"wave settles close to still");
        check(farFirst>.01 && returnLater>.001,"packet reaches far wall and returns");
        WaterWaves irregular=new WaterWaves();irregular.step(0);
        java.util.Random r=new java.util.Random(171);
        long now=0;
        for(int i=0;i<1200;i++) {
            irregular.kick(r.nextFloat(),r.nextFloat()*2-1);
            now+=i%97==0?2500:1+r.nextInt(80);irregular.step(now);
            check(peak(irregular)<1.0f,"repeated shocks and delayed frames remain stable");
            check(Math.abs(mean(irregular))<.000002f,"stress test conserves mean");
        }
        irregular.step(now+7000);check(peak(irregular)==0,"long idle clears energy");
        irregular.kick(Float.NaN,1);irregular.kick(0,Float.POSITIVE_INFINITY);
        irregular.step(now+7040);check(peak(irregular)==0,"invalid input is ignored");
        irregular.reset();irregular.step(0);check(peak(irregular)==0,"reset is calm");
        System.out.println("PASS reflected water physics: "+checks+" assertions; early="+early+", late="+late+", far="+farFirst+", return="+returnLater);
    }
}
