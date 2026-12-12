import java.lang.reflect.*;

public final class FlowRefractionTest {
    public static void main(String[] args) throws Exception {
        Class<?> type=Class.forName("com.android.systemui.qs.LiquidGlass$PrismDispersion");
        Constructor<?> create=type.getDeclaredConstructor(float.class,float.class,float.class);
        Method map=type.getDeclaredMethod("map",float.class,float.class);
        Field x=type.getDeclaredField("x"),y=type.getDeclaredField("y");
        create.setAccessible(true);map.setAccessible(true);x.setAccessible(true);y.setAccessible(true);
        float[][] samples={
            {360,240,179.5f,0,-4.9890584f,0},
            {360,240,160,100,-1.7280576f,-1.0800360f},
            {360,240,0,119.5f,0,-4.5988544f},
            {416,180,200,75,-5.3588735f,-2.0095776f},
            {100,100,45,45,-.7704465f,-.7704465f},
            {360,240,50,30,-.000000010166f,-.0000000061f}
        };
        for(float[] s:samples) {
            Object lens=create.newInstance(s[0],s[1],1f);
            map.invoke(lens,s[2],s[3]);
            near(x.getFloat(lens),s[4]);near(y.getFloat(lens),s[5]);
            Object max=create.newInstance(s[0],s[1],2f);
            map.invoke(max,s[2],s[3]);
            near(x.getFloat(max),2*s[4]);near(y.getFloat(max),2*s[5]);
            map.invoke(lens,-s[2],-s[3]);
            near(x.getFloat(lens),-s[4]);near(y.getFloat(lens),-s[5]);
        }
        Object zero=create.newInstance(416f,468f,0f);
        map.invoke(zero,200f,200f);near(x.getFloat(zero),0);near(y.getFloat(zero),0);
        Object center=create.newInstance(416f,468f,2f);
        map.invoke(center,0f,0f);near(x.getFloat(center),0);near(y.getFloat(center),0);
        // Square-corner dispersion has no dominant-side switch at the diagonal.
        Object corner=create.newInstance(360f,240f,1f);
        float[] a=new float[3];
        for(int i=0;i<3;i++) {
            map.invoke(corner,149.99f+i*.01f,100f);a[i]=x.getFloat(corner);
        }
        near((a[1]-a[0])/.01f,(a[2]-a[1])/.01f);
        System.out.println("PASS: GlassMirror RGB dispersion reference vectors, strength, symmetry, neutral center, continuous corners");
    }
    private static void near(float a,float b) {
        if(!Float.isFinite(a)||Math.abs(a-b)>.002f)throw new AssertionError(a+" vs "+b);
    }
}
