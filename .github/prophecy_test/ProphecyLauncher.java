// SPDX-License-Identifier: BSD-3-Clause
package org.mamedev.mame;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.net.Uri;
import android.graphics.Color;
import android.widget.*;
import android.view.Gravity;
import java.io.*;
import java.security.MessageDigest;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipEntry;

public final class ProphecyLauncher extends Activity {
    private static final String[] NAMES = {"ic12_v17.bin", "ic22_v17.bin"};
    private static final int[] SIZES = {524288, 131072};
    private static final String[] HASHES = {
        "2dc101c1fad46366cfec43e450844a9e3b613d8c",
        "d394c371279fa7a8c3660bf6c78ea65a0c2a6db0"
    };
    private TextView status;
    private Button start, pick;
    private boolean importing;
    private boolean launched;
    private void launchEngine() {
        if(launched || !ready()) return;
        launched=true;
        startActivity(new Intent(this,MAME.class));
        finish();
    }
    private File romDir() { return new File(getFilesDir(), "roms/korgprop"); }

    private static String hash(byte[] bytes) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-1").digest(bytes);
        StringBuilder s = new StringBuilder();
        for (byte b : digest) s.append(String.format(java.util.Locale.US, "%02x", b & 255));
        return s.toString();
    }

    private boolean ready() {
        try {
            for (int i=0;i<2;i++) {
                File f=new File(romDir(),NAMES[i]);
                if (!f.isFile() || f.length()!=SIZES[i]) return false;
                ByteArrayOutputStream out=new ByteArrayOutputStream(SIZES[i]);
                try (InputStream in=new FileInputStream(f)) {
                    byte[] buf=new byte[8192]; int n;
                    while ((n=in.read(buf))!=-1) out.write(buf,0,n);
                }
                if (!HASHES[i].equals(hash(out.toByteArray()))) return false;
            }
            return true;
        } catch(Exception e) { return false; }
    }

    private void refresh(String detail) {
        boolean ok = ready();
        status.setText((ok ? "ROM 1.7: VERIFIED" : "ROM 1.7: NOT IMPORTED") +
                (detail==null ? "" : "\n"+detail));
        start.setEnabled(ok && !importing);
        pick.setEnabled(!importing);
    }
    // A personal, offline APK can include the user's own verified ROMs as assets.
    // The public build never includes them. No second application is needed.
    private boolean installBundledRoms() throws Exception {
        byte[][] data=new byte[2][];
        for(int i=0;i<2;i++) {
            try(InputStream in=getAssets().open("firmware/"+NAMES[i])) {
                ByteArrayOutputStream out=new ByteArrayOutputStream(SIZES[i]);
                byte[] buf=new byte[8192];int n;
                while((n=in.read(buf))!=-1) {
                    if(out.size()+n>SIZES[i])throw new IOException("Wrong bundled ROM size");
                    out.write(buf,0,n);
                }
                data[i]=out.toByteArray();
            } catch(java.io.FileNotFoundException e) { return false; }
            if(data[i].length!=SIZES[i]||!HASHES[i].equals(hash(data[i])))
                throw new IOException("Bundled ROM verification failed: "+NAMES[i]);
        }
        File dir=romDir();
        if(!dir.isDirectory()&&!dir.mkdirs())throw new IOException("Cannot create ROM directory");
        for(int i=0;i<2;i++){
            File temp=new File(dir,NAMES[i]+".tmp");
            try(FileOutputStream out=new FileOutputStream(temp)){out.write(data[i]);out.getFD().sync();}
            if(!temp.renameTo(new File(dir,NAMES[i])))throw new IOException("Cannot install bundled ROM "+NAMES[i]);
        }
        if(!ready())throw new IOException("Bundled ROM installation failed");
        return true;
    }
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout l=new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setPadding(32,32,32,32);
        l.setGravity(Gravity.CENTER_HORIZONTAL);
        l.setBackgroundColor(Color.rgb(20,25,31));
        TextView title=new TextView(this);
        title.setText("SILVETON MOSS");
        title.setTextSize(25); title.setTextColor(Color.WHITE);
        l.addView(title);
        TextView desc=new TextView(this);
        desc.setText("Original Prophecy 1.7 firmware.\nPersonal APKs install the verified bundled firmware automatically.\nPublic APKs support local ROM ZIP import.");
        desc.setTextSize(16); desc.setTextColor(0xffc7d2df);
        desc.setPadding(0,24,0,20); l.addView(desc);
        status=new TextView(this); status.setTextSize(18); status.setTextColor(0xffb7e5c7);
        l.addView(status);
        pick=new Button(this); pick.setText("IMPORT ROM ZIP");
        pick.setOnClickListener(v -> {
            Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("*/*");
            startActivityForResult(i,10);
        });
        l.addView(pick,new LinearLayout.LayoutParams(-1,-2));
        start=new Button(this); start.setText("START ORIGINAL ENGINE");
        start.setOnClickListener(v -> launchEngine());
        l.addView(start,new LinearLayout.LayoutParams(-1,-2));
        TextView info=new TextView(this);
        info.setText("Original Prophecy engine. Import ROM 1.7 once, then the integrated player opens automatically. All controls use firmware readback. CC2, CC11 and aftertouch input are ignored.");
        info.setTextSize(14); info.setTextColor(0xffc7d2df); l.addView(info);
        setContentView(l); refresh(null);
        if(ready()) {launchEngine();return;}
        try {
            if(installBundledRoms()){launchEngine();return;}
        }catch(Exception e){refresh("ROM installation failed: "+e.getMessage());}
    }
    @Override protected void onActivityResult(int request,int result,Intent data) {
        super.onActivityResult(request,result,data);
        if(request!=10 || result!=RESULT_OK || data==null || data.getData()==null || importing) return;
        importing=true; refresh("Checking archive...");
        final Uri uri=data.getData();
        new Thread(() -> {
            String resultText;
            try {
                byte[][] matched=new byte[2][];
                long total=0; int entries=0;
                try(InputStream stream=getContentResolver().openInputStream(uri);
                    ZipInputStream zip=new ZipInputStream(stream)) {
                    ZipEntry e; byte[] buffer=new byte[8192];
                    while((e=zip.getNextEntry())!=null) {
                        if(++entries>512) throw new IOException("Too many ZIP entries");
                        ByteArrayOutputStream out=new ByteArrayOutputStream();
                        long size=0; int n;
                        while((n=zip.read(buffer))!=-1) {
                            total+=n; size+=n;
                            if(total>32L*1024*1024) throw new IOException("Archive exceeds 32 MiB");
                            if(size<=SIZES[0]) out.write(buffer,0,n);
                        }
                        if(!e.isDirectory()) for(int i=0;i<2;i++) {
                            if(size==SIZES[i]) {
                                byte[] b=out.toByteArray();
                                if(HASHES[i].equals(hash(b))) matched[i]=b;
                            }
                        }
                        zip.closeEntry();
                    }
                }
                if(matched[0]==null || matched[1]==null) throw new IOException("Both exact v1.7 ROMs were not found");
                File dir=romDir();
                if(!dir.isDirectory() && !dir.mkdirs()) throw new IOException("Cannot create ROM directory");
                for(int i=0;i<2;i++) {
                    File temp=new File(dir,NAMES[i]+".tmp");
                    try(FileOutputStream f=new FileOutputStream(temp)) {
                        f.write(matched[i]); f.getFD().sync();
                    }
                    if(!temp.renameTo(new File(dir,NAMES[i]))) throw new IOException("Cannot install ROM "+NAMES[i]);
                }
                resultText=ready() ? "Both files match the original SHA-1 values." : "ROM verification failed.";
            } catch(Exception e) { resultText="Import failed: "+e.getMessage(); }
            final String message=resultText;
            runOnUiThread(() -> { if(isFinishing() || isDestroyed()) return; importing=false; refresh(message); if(ready()) launchEngine(); });
        },"rom-import").start();
    }
}
