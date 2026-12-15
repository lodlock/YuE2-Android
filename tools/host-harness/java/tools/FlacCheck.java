package tools;

import com.postcog.yue2.core.audio.FlacEncoder;
import java.io.File;
public class FlacCheck { public static void main(String[] a) throws Exception {
  long t=System.nanoTime(); File f=FlacEncoder.INSTANCE.convertWav(new File(a[0]), false);
  System.out.println("flac "+f+" "+f.length()+" B in "+(System.nanoTime()-t)/1000000+" ms");
}}
