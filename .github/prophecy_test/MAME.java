// SPDX-License-Identifier: BSD-3-Clause
package org.mamedev.mame;

import android.os.*;
import android.content.Context;
import android.media.midi.*;
import android.view.*;
import android.widget.*;
import android.graphics.Color;
import java.io.File;
import java.io.IOException;
import org.libsdl.app.SDLActivity;

public final class MAME extends SDLActivity {
    private static native void nativeInitMidi();
    private static native boolean nativePushMidi(byte[] bytes,int off,int len);
    private static native int nativeMidiDrops();
    private volatile boolean bridgeReady=false;
    private MidiManager manager;
    private MidiDevice device;
    private MidiOutputPort port;
    private int opening=-1, generation=0, deviceId=-1, program=0;
    private boolean destroyed=false;
    private TextView midiStatus, programStatus;
    private final Handler handler=new Handler(Looper.getMainLooper());
    private String connection="MIDI: waiting";
    private synchronized void send(int... msg) {
        if(!bridgeReady) return;
        byte[] b=new byte[msg.length];
        for(int i=0;i<msg.length;i++) b[i]=(byte)msg[i];
        nativePushMidi(b,0,b.length);
    }
    // Complete channel messages only; running status is preserved.
    // CC2, CC11 and poly/channel pressure are deliberately not forwarded.
    // SysEx and system common/realtime messages are not part of this test host.
    private final MidiReceiver receiver=new MidiReceiver() {
        private int running=0, need=0, count=0, first=0;
        private boolean sysex=false;
        @Override public synchronized void onSend(byte[] bytes,int off,int len,long timestamp) {
            for(int i=off;i<off+len;i++) {
                int b=bytes[i]&255;
                if(b>=0xf8) continue;
                if(b>=0xf0) { sysex=b==0xf0; running=0; count=0; continue; }
                if(sysex) continue;
                if((b&128)!=0) {
                    running=b; count=0; int type=b&0xf0;
                    need=(type==0xc0||type==0xd0)?1:2;
                    continue;
                }
                if(running==0) continue;
                int type=running&0xf0;
                if(need==1) {
                    if(type!=0xd0) send(running,b);
                } else if(count==0) {
                    first=b; count=1;
                } else {
                    if(type!=0xa0 && !(type==0xb0&&(first==2||first==11))) send(running,first,b);
                    count=0;
                }
            }
        }
        @Override public synchronized void onFlush() {
            running=0; count=0; sysex=false;
        }
    };
    private void closeMidi() {
        generation++;
        opening=-1;
        if(port!=null) {
            try {port.disconnect(receiver); port.close();}catch(IOException ignored){}
            port=null;
        }
        if(device!=null) {
            try{device.close();}catch(IOException ignored){}
            device=null;
        }
        deviceId=-1; try { receiver.flush(); } catch(IOException ignored) {}
    }
    private void chooseMidi() {
        if(destroyed||manager==null||port!=null||opening>=0) return;
        MidiDeviceInfo selected=null;
        for(MidiDeviceInfo info:manager.getDevices()) {
            if(info.getOutputPortCount()==0) continue;
            if(selected==null||info.getType()==MidiDeviceInfo.TYPE_USB) selected=info;
            if(info.getType()==MidiDeviceInfo.TYPE_USB) break;
        }
        if(selected==null) { connection="MIDI: no input"; return; }
        final MidiDeviceInfo info=selected;
        final int epoch=++generation;
        opening=info.getId();
        manager.openDevice(info,d -> {
            if(destroyed||epoch!=generation) {
                if(d!=null) try{d.close();}catch(IOException ignored){}
                return;
            }
            opening=-1;
            if(d==null) {connection="MIDI: open failed"; return;}
            MidiOutputPort p=d.openOutputPort(0);
            if(p==null) {try{d.close();}catch(IOException ignored){} connection="MIDI: port unavailable";return;}
            device=d; port=p; deviceId=info.getId();
            p.connect(receiver);
            String name=info.getProperties().getString(MidiDeviceInfo.PROPERTY_NAME,"external keyboard");
            connection="MIDI: "+name;
        },handler);
    }
    private final MidiManager.DeviceCallback devices=new MidiManager.DeviceCallback() {
        @Override public void onDeviceAdded(MidiDeviceInfo info){chooseMidi();}
        @Override public void onDeviceRemoved(MidiDeviceInfo info) {
            if(info.getId()==deviceId||info.getId()==opening) {
                send(0xb0,123,0);
                closeMidi(); connection="MIDI: disconnected"; chooseMidi();
            }
        }
    };
    private final Runnable monitor=new Runnable() {
        @Override public void run() {
            if(destroyed)return;
            midiStatus.setText(connection+(bridgeReady?" | queue drops: "+nativeMidiDrops():" | booting"));
            handler.postDelayed(this,500);
        }
    };
    @Override protected String[] getArguments() {
        String base=getFilesDir().getAbsolutePath();
        return new String[]{"korgprop","-rompath",base+"/roms","-samplerate","48000",
            "-video","soft","-skip_gameinfo","-nvram_directory",base+"/nvram",
            "-cfg_directory",base+"/cfg","-input_directory",base+"/inp",
            "-state_directory",base+"/sta"};
    }
    @Override protected void main() {
        nativeInitMidi();
        bridgeReady=true;
        super.main();
        bridgeReady=false;
    }
    private Button addButton(LinearLayout row,String name,Runnable action) {
        Button b=new Button(this); b.setText(name);
        b.setOnClickListener(v->action.run()); row.addView(b,new LinearLayout.LayoutParams(0,-2,1));
        return b;
    }
    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        if(mBrokenLibraries||mLayout==null)return;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        LinearLayout panel=new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackgroundColor(0xee14191f);
        midiStatus=new TextView(this); midiStatus.setTextColor(Color.WHITE); panel.addView(midiStatus);
        programStatus=new TextView(this); programStatus.setText("MIDI program: 0 (channel 1)"); programStatus.setTextColor(Color.WHITE);
        panel.addView(programStatus);
        LinearLayout buttons=new LinearLayout(this);
        addButton(buttons,"OK",()->{
            onNativeKeyDown(KeyEvent.KEYCODE_ENTER);
            handler.postDelayed(()->onNativeKeyUp(KeyEvent.KEYCODE_ENTER),90);
        });
        addButton(buttons,"PROG -",()->{program=(program+127)%128; send(0xc0,program); programStatus.setText("MIDI program: "+program+" (channel 1)");});
        addButton(buttons,"PROG +",()->{program=(program+1)%128; send(0xc0,program); programStatus.setText("MIDI program: "+program+" (channel 1)");});
        Button note=addButton(buttons,"HOLD C4",()->{});
        note.setOnTouchListener((v,e)->{
            if(e.getActionMasked()==MotionEvent.ACTION_DOWN)send(0x90,60,100);
            if(e.getActionMasked()==MotionEvent.ACTION_UP||e.getActionMasked()==MotionEvent.ACTION_CANCEL)send(0x80,60,0);
            return true;
        });
        addButton(buttons,"PANIC",()->{for(int ch=0;ch<16;ch++){send(0xb0|ch,64,0);send(0xb0|ch,123,0);}});
        panel.addView(buttons);
        RelativeLayout.LayoutParams params=new RelativeLayout.LayoutParams(-1,-2);
        params.addRule(RelativeLayout.ALIGN_PARENT_BOTTOM);
        mLayout.addView(panel,params);
        manager=(MidiManager)getSystemService(Context.MIDI_SERVICE);
        if(manager!=null){manager.registerDeviceCallback(devices,handler);chooseMidi();}
        handler.post(monitor);
    }
    @Override protected void onPause() {
        if(bridgeReady) {send(0x80,60,0); send(0xb0,123,0);}
        super.onPause();
    }
    @Override protected void onDestroy() {
        destroyed=true; handler.removeCallbacksAndMessages(null);
        if(manager!=null)manager.unregisterDeviceCallback(devices);
        closeMidi(); super.onDestroy();
    }
}
