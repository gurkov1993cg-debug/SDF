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
    private static native long nativePortamentoSnapshot();
    // Program group 1 parameter IDs verified in the pinned Prophecy editor manifest.
    private static final int PORTA_MODE=173, PORTA_TIME=174, PORTA_VEL=175, PORTA_SW=640;
    private final java.util.concurrent.atomic.AtomicInteger portaEpoch=new java.util.concurrent.atomic.AtomicInteger();
    private Button portaSwitch, portaTime, portaMode, portaVelocity, portaRead;
    private TextView portaStatus;
    private int portaOn, portaFingered, portaTimeValue, portaVelocityValue, portaKnownEpoch=-1;
    private int portaRequestEpoch=-1, portaAttempts=0;
    private boolean portaStarted=false, portaWaiting=false, portaQueued=false;
    private long portaReadAfter=0, portaDeadline=0, portaRequestGeneration=0;
    private volatile boolean bridgeReady=false;
    private MidiManager manager;
    private MidiDevice device;
    private MidiOutputPort port;
    private int opening=-1, generation=0, deviceId=-1, program=0;
    private boolean destroyed=false;
    private TextView midiStatus, programStatus;
    private final Handler handler=new Handler(Looper.getMainLooper());
    private String connection="MIDI: waiting";
    private synchronized boolean send(int... msg) {
        if(!bridgeReady || msg.length==0) return false;
        byte[] b=new byte[msg.length];
        for(int i=0;i<msg.length;i++) b[i]=(byte)msg[i];
        boolean ok=nativePushMidi(b,0,b.length);
        if(ok && (msg[0]==0xc0 || (msg.length==3 && msg[0]==0xb0 &&
                (msg[1]==5 || msg[1]==65 || msg[1]==84)))) {
            int epoch=portaEpoch.incrementAndGet();
            handler.post(()->{if(!destroyed && epoch==portaEpoch.get()) queuePortaRead(850);});
        }
        return ok;
    }
    private synchronized void selectProgram(int p) {
        if(!bridgeReady) return;
        byte[] b={(byte)0xb0,0,0,(byte)0xb0,32,(byte)(p/64),(byte)0xc0,(byte)(p%64)};
        if(!nativePushMidi(b,0,b.length)) return;
        program=p;
        programStatus.setText(String.format(java.util.Locale.US,"Program requested: %s%02d (MIDI ch 1)",p<64?"A":"B",p%64));
        portaEpoch.incrementAndGet();
        queuePortaRead(850);
    }
    private void updatePortaUI() {
        if(portaSwitch==null) return;
        boolean known=bridgeReady && portaKnownEpoch==portaEpoch.get();
        portaSwitch.setText(known ? (portaOn==1?"PORTA ON":"PORTA OFF") : "PORTA --");
        portaTime.setText(known ? "TIME "+portaTimeValue : "TIME --");
        portaMode.setText(known ? (portaFingered==1?"FINGERED":"NORMAL") : "MODE --");
        portaVelocity.setText(known ? "VEL "+portaVelocityValue : "VEL --");
        for(Button b:new Button[]{portaSwitch,portaTime,portaMode,portaVelocity}) b.setEnabled(known);
        portaRead.setEnabled(bridgeReady && !portaWaiting && !portaQueued);
        if(known) portaStatus.setText("PORTAMENTO | confirmed by original firmware");
        else if(portaWaiting||portaQueued) portaStatus.setText("PORTAMENTO | reading original firmware...");
        else portaStatus.setText("PORTAMENTO | no confirmed reply; use READ (MIDI ch 1 / SysEx)");
    }
    private void queuePortaRead(long delay) {
        portaKnownEpoch=-1;
        portaQueued=true; portaAttempts=0;
        portaReadAfter=SystemClock.elapsedRealtime()+delay;
        updatePortaUI();
    }
    private void pollPortamento() {
        if(!bridgeReady || destroyed)return;
        long now=SystemClock.elapsedRealtime();
        if(!portaStarted){portaStarted=true; queuePortaRead(2000);}
        if(portaWaiting) {
            long s=nativePortamentoSnapshot();
            if((s>>>32)!=portaRequestGeneration) {
                portaWaiting=false;
                if(portaRequestEpoch==portaEpoch.get() && !portaQueued) {
                    portaOn=(int)(s&255); portaFingered=(int)((s>>>8)&255);
                    portaTimeValue=(int)((s>>>16)&255); portaVelocityValue=(int)((s>>>24)&255)-99;
                    portaKnownEpoch=portaRequestEpoch;
                }
                updatePortaUI();
            } else if(now>=portaDeadline) {
                portaWaiting=false;
                // Do not mistake an old reply for a new program. Require a deliberate READ.
                portaQueued=false; portaKnownEpoch=-1;
                updatePortaUI();
            }
        }
        if(portaQueued && !portaWaiting && now>=portaReadAfter) {
            portaRequestGeneration=nativePortamentoSnapshot()>>>32;
            portaRequestEpoch=portaEpoch.get();
            portaAttempts++;
            if(send(0xf0,0x42,0x30,0x41,0x10,0x00,0xf7)) {
                portaWaiting=true; portaQueued=false; portaDeadline=now+12000;
            } else if(portaAttempts>=3) {
                portaQueued=false;
            } else portaReadAfter=now+500;
            updatePortaUI();
        }
    }
    private synchronized void editPorta(int parameter,int value,int epoch) {
        if(!bridgeReady || portaKnownEpoch!=epoch || portaEpoch.get()!=epoch) return;
        // Exact Korg PARAMETER CHANGE wire format, signed 14-bit value.
        if(send(0xf0,0x42,0x30,0x41,0x41,1,parameter&127,(parameter>>7)&127,
                value&127,(value>>7)&127,0xf7)) {
            portaEpoch.incrementAndGet();
            queuePortaRead(450);
        }
    }
    private void portaNumber(String title,int param,int low,int high,int initial) {
        final int epoch=portaKnownEpoch;
        if(epoch!=portaEpoch.get() || !bridgeReady)return;
        LinearLayout box=new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL); box.setPadding(24,16,24,16);
        TextView value=new TextView(this); value.setTextSize(22);
        value.setText(Integer.toString(initial)); box.addView(value);
        SeekBar bar=new SeekBar(this); bar.setMax(high-low); bar.setProgress(initial-low); box.addView(bar);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            @Override public void onProgressChanged(SeekBar s,int progress,boolean user){value.setText(Integer.toString(progress+low));}
            @Override public void onStartTrackingTouch(SeekBar s){}
            @Override public void onStopTrackingTouch(SeekBar s){}
        });
        new android.app.AlertDialog.Builder(this).setTitle(title).setView(box)
            .setNegativeButton("CANCEL",null)
            .setPositiveButton("APPLY",(dialog,which)->editPorta(param,bar.getProgress()+low,epoch)).show();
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
            pollPortamento();
            handler.postDelayed(this,250);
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
        programStatus=new TextView(this); programStatus.setText("Program: firmware startup (MIDI ch 1)"); programStatus.setTextColor(Color.WHITE);
        panel.addView(programStatus);
        LinearLayout buttons=new LinearLayout(this);
        addButton(buttons,"OK",()->{
            onNativeKeyDown(KeyEvent.KEYCODE_ENTER);
            handler.postDelayed(()->onNativeKeyUp(KeyEvent.KEYCODE_ENTER),90);
        });
        addButton(buttons,"PROG -",()->selectProgram((program+127)%128));
        addButton(buttons,"PROG +",()->selectProgram((program+1)%128));
        Button note=addButton(buttons,"HOLD C4",()->{});
        note.setOnTouchListener((v,e)->{
            if(e.getActionMasked()==MotionEvent.ACTION_DOWN)send(0x90,60,100);
            if(e.getActionMasked()==MotionEvent.ACTION_UP||e.getActionMasked()==MotionEvent.ACTION_CANCEL)send(0x80,60,0);
            return true;
        });
        addButton(buttons,"PANIC",()->{for(int ch=0;ch<16;ch++){send(0xb0|ch,64,0);send(0xb0|ch,123,0);}});
        panel.addView(buttons);
        portaStatus=new TextView(this); portaStatus.setTextColor(0xffc7d2df);
        panel.addView(portaStatus);
        LinearLayout portaRow=new LinearLayout(this);
        portaSwitch=addButton(portaRow,"PORTA --",()->editPorta(PORTA_SW,1-portaOn,portaKnownEpoch));
        portaTime=addButton(portaRow,"TIME --",()->portaNumber("Portamento Time (0–99)",PORTA_TIME,0,99,portaTimeValue));
        portaMode=addButton(portaRow,"MODE --",()->editPorta(PORTA_MODE,1-portaFingered,portaKnownEpoch));
        portaVelocity=addButton(portaRow,"VEL --",()->portaNumber("Portamento Velocity (-99 to +99)",PORTA_VEL,-99,99,portaVelocityValue));
        portaRead=addButton(portaRow,"READ",()->{portaEpoch.incrementAndGet(); queuePortaRead(0);});
        panel.addView(portaRow);
        updatePortaUI();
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
