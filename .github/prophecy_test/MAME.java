// SPDX-License-Identifier: BSD-3-Clause
package org.mamedev.mame;
import android.os.*;
import android.content.Context;
import android.media.midi.*;
import android.graphics.Color;
import android.view.*;
import android.widget.*;
import android.app.AlertDialog;
import java.io.*;
import java.util.*;
import org.libsdl.app.SDLActivity;

public final class MAME extends SDLActivity {
    private static native void nativeInitMidi();
    private static native boolean nativePushMidi(byte[] bytes,int off,int len);
    private static native int nativeMidiDrops();
    private static native long nativeDrainedBytes();
    private static native int nativeChannel();
    private static native long nativeClockMs();
    private static native String nativeLcd();
    private static native byte[] nativeDump(int group);
    private static native boolean nativePanelPulse(int row,int bit);

    private volatile boolean bridgeReady=false, playingReady=false;
    private volatile int channel=-1,inputChannel=-1,transpose=0,octave=0;
    private boolean identityConfirmed=false;
    private final AndroidPcm pcm=new AndroidPcm();
    private final java.util.concurrent.atomic.AtomicLong midiNotes=new java.util.concurrent.atomic.AtomicLong(),sentNotes=new java.util.concurrent.atomic.AtomicLong();
    private volatile int lastMidiChannel=-1;
    private long programSelectAt=0;
    private int queuedProgram=-1;
    private Button programButton;
    private TextView audioStatus;
    private boolean destroyed=false;
    private final Handler handler=new Handler(Looper.getMainLooper());
    private MidiManager manager; private MidiDevice device; private MidiOutputPort port;
    private int opening=-1,deviceId=-1,deviceGeneration=0;
    private String connection="MIDI: waiting", message="Waiting for original firmware";
    private byte[] program,global;
    private int pgGen,glGen,currentProgram=0;
    private long identityAt=-1000,requestAt=0,requestDeadline=0,lastEmu=0,lastWall=0;
    private int requestGroup=-1,requestBase=0;
    private byte[] pendingMessage;
    private int pendingGroup=1;
    private long pendingAt=0;
    private FirmwareProtocol.Param expectedParam;
    private Integer expectedValue;
    private byte[] expectedProgram;
    private boolean needProgram=true,needGlobal=true;
    private List<FirmwareProtocol.Param> params=Collections.emptyList();
    private final int INK=0xff141918,PAPER=0xffe0e7d3,LIGHT=0xfff2f6e6,MID=0xffbac5ad,DARK=0xff1a1e1f;
    private TextView status,lcd,programLabel;
    private LinearLayout body,tabs,keyboard;
    private final List<Button> editButtons=new ArrayList<>();
    private String page="PLAY";
    private final String[] pages={"PLAY","BASIC","OSC1","OSC2","PITCH","SHAPE","MIXER","FILTER","AMP","LFO","EG","EFFECTS","SCALE","MIDI","PANEL"};
    private final Map<Integer,Integer> heldNotes=new HashMap<>();
    private final Object noteLock=new Object();

    private boolean push(byte[] b) {return bridgeReady&&b!=null&&nativePushMidi(b,0,b.length);}
    private boolean busy(){return pendingMessage!=null||requestGroup>=0;}
    private void updateStatus(String s){message=s;if(status!=null)status.setText(message+" | "+connection);}
    private void panic(){
        synchronized(noteLock){
            if(bridgeReady&&channel>=0){
                for(int n:new HashSet<>(heldNotes.values()))push(FirmwareProtocol.bytes(0x80|channel,n,0));
                push(FirmwareProtocol.bytes(0xb0|channel,64,0,0xb0|channel,120,0,0xb0|channel,123,0));
            }
            heldNotes.clear();
        }
    }
    private void note(int key,int velocity,boolean on) { noteFrom(16,key,velocity,on); }
    private void noteFrom(int source,int key,int velocity,boolean on) {
        synchronized(noteLock){
            if(!playingReady||channel<0)return;
            if(on&&velocity>0){
                int actual=Math.max(0,Math.min(127,key+transpose+12*octave));
                int token=(source<<8)|key;
                Integer old=heldNotes.put(token,actual);
                if(old!=null)push(FirmwareProtocol.bytes(0x80|channel,old,0));
                if(push(FirmwareProtocol.bytes(0x90|channel,actual,velocity)))sentNotes.incrementAndGet();
                else heldNotes.remove(token);
            }else{
                Integer actual=heldNotes.remove((source<<8)|key);
                if(actual!=null)push(FirmwareProtocol.bytes(0x80|channel,actual,0));
            }
        }
    }
    private void playMessage(int s,int a,int b){
        int type=s&0xf0;
        if(type==0x90&&b>0){midiNotes.incrementAndGet();lastMidiChannel=s&15;}
        if(!playingReady||channel<0||(inputChannel>=0&&(s&15)!=inputChannel))return;
        if(type==0x90||type==0x80){noteFrom(s&15,a,b,type==0x90);return;}
        if(type==0xa0||type==0xd0||type==0xc0)return;
        if(type==0xb0&&(a==1||a==2||a==11||a==5||a==65||a==84||a==0||a==32||a==6||a==38||a==96||a==97||a>=98&&a<=101))return;
        if(type==0xb0||type==0xe0)push(FirmwareProtocol.bytes(type|channel,a,b));
    }
    private final MidiReceiver receiver=new MidiReceiver(){
        private int running=0,need=0,count=0,first=0;
        private boolean sysex=false;
        @Override public synchronized void onSend(byte[] bytes,int off,int len,long timestamp){
            for(int i=off;i<off+len;i++){
                int b=bytes[i]&255;
                if(b>=0xf8)continue;
                if(b>=0xf0){sysex=b==0xf0;running=0;count=0;continue;}
                if(sysex)continue;
                if((b&128)!=0){running=b;count=0;int t=b&0xf0;need=(t==0xc0||t==0xd0)?1:2;continue;}
                if(running==0)continue;
                if(need==1){MAME.this.playMessage(running,b,0);}
                else if(count==0){first=b;count=1;}
                else {MAME.this.playMessage(running,first,b);count=0;}
            }
        }
        @Override public synchronized void onFlush(){running=0;count=0;sysex=false;}
    };
    private void closeMidi(){
        deviceGeneration++;opening=-1;
        if(port!=null){try{port.disconnect(receiver);port.close();}catch(IOException ignored){}port=null;}
        if(device!=null){try{device.close();}catch(IOException ignored){}device=null;}
        deviceId=-1;try{receiver.flush();}catch(IOException ignored){}
    }
    private void chooseMidi(){
        if(destroyed||manager==null||port!=null||opening>=0)return;
        MidiDeviceInfo selected=null;
        for(MidiDeviceInfo info:manager.getDevices()){
            if(info.getOutputPortCount()==0)continue;
            if(selected==null||info.getType()==MidiDeviceInfo.TYPE_USB)selected=info;
            if(info.getType()==MidiDeviceInfo.TYPE_USB)break;
        }
        if(selected==null){connection="MIDI: no input";return;}
        final MidiDeviceInfo info=selected;final int epoch=++deviceGeneration;opening=info.getId();
        manager.openDevice(info,d->{
            if(destroyed||epoch!=deviceGeneration){if(d!=null)try{d.close();}catch(IOException ignored){}return;}
            opening=-1;
            if(d==null){connection="MIDI: open failed";return;}
            MidiOutputPort p=d.openOutputPort(0);
            if(p==null){try{d.close();}catch(IOException ignored){}connection="MIDI: port unavailable";return;}
            device=d;port=p;deviceId=info.getId();p.connect(receiver);
            connection="MIDI: "+info.getProperties().getString(MidiDeviceInfo.PROPERTY_NAME,"external keyboard");
        },handler);
    }
    private final MidiManager.DeviceCallback devices=new MidiManager.DeviceCallback(){
        @Override public void onDeviceAdded(MidiDeviceInfo i){chooseMidi();}
        @Override public void onDeviceRemoved(MidiDeviceInfo i){if(i.getId()==deviceId||i.getId()==opening){panic();closeMidi();chooseMidi();}}
    };
    private void request(int group,long now){
        if(!push(FirmwareProtocol.request(channel,group))){updateStatus("MIDI request queue full");return;}
        requestGroup=group;requestBase=group==1?pgGen:glGen;requestDeadline=SystemClock.elapsedRealtime()+6000;
    }
    private void begin(byte[] command,int group,int delay,FirmwareProtocol.Param param,Integer value,byte[] full){
        if(!playingReady||busy()||queuedProgram>=0||nativeClockMs()<programSelectAt){updateStatus("Wait for firmware readback");return;}
        if(!push(command)){updateStatus("Command queue full");return;}
        pendingMessage=command;pendingGroup=group;pendingAt=nativeClockMs()+delay;
        expectedParam=param;expectedValue=value;expectedProgram=full;
        updateStatus("Applying to original firmware");setEnabledState();
    }
    private void finishRequest(boolean success) {
        if(pendingMessage!=null){
            boolean match=success;
            if(match&&expectedParam!=null)match=Objects.equals(expectedParam.read(expectedParam.group==1?program:global),expectedValue);
            if(match&&expectedProgram!=null)match=Arrays.equals(expectedProgram,program);
            updateStatus(match?"Firmware readback verified":"Not confirmed by firmware; displayed values are actual readback");
            pendingMessage=null;expectedParam=null;expectedValue=null;expectedProgram=null;
        }else if(!success)updateStatus("Editor readback unavailable; playing remains enabled");
        else updateStatus("Original firmware ready");
        requestGroup=-1;
        rebuildPage();
    }
    private final Runnable monitor=new Runnable(){
        @Override public void run(){
            if(destroyed)return;
            if(bridgeReady){
                long now=nativeClockMs(),wall=SystemClock.elapsedRealtime();
                String screen=nativeLcd();
                if(lcd!=null&&!lcd.getText().toString().equals(screen))lcd.setText(screen);
                boolean pageReady=screen!=null&&screen.matches("(?s)^[AB][0-9][0-9]:.*");
                int ch=nativeChannel();
                if(ch>=0){if(channel>=0&&channel!=ch)panic();channel=ch;identityConfirmed=true;}
                if(!identityConfirmed&&(pageReady||now>=5000)&&now-identityAt>=1500){if(push(FirmwareProtocol.bytes(0xf0,0x7e,0x7f,6,1,0xf7)))identityAt=now;}
                if(channel<0&&(pageReady||now>=5000))channel=0; // Default factory channel; later identity overrides it.
                byte[] p=nativeDump(1),g=nativeDump(0);
                int pv=FirmwareProtocol.generation(p),gv=FirmwareProtocol.generation(g);
                boolean changed=false;
                if(pv!=0&&pv!=pgGen){pgGen=pv;if(now>=programSelectAt){program=FirmwareProtocol.raw(p,FirmwareProtocol.PROGRAM_SIZE);changed=true;}}
                if(gv!=0&&gv!=glGen){glGen=gv;global=FirmwareProtocol.raw(g,FirmwareProtocol.GLOBAL_SIZE);changed=true;}
                if(!playingReady&&channel>=0&&(pageReady||identityConfirmed||now>=5000)){
                    playingReady=true;updateStatus(identityConfirmed?"Firmware MIDI ready":"MIDI enabled; firmware channel 1 fallback");changed=true;
                }
                if(pageReady&&queuedProgram<0&&now>=programSelectAt){int index=(screen.charAt(0)=='B'?64:0)+10*(screen.charAt(1)-'0')+(screen.charAt(2)-'0');if(index>=0&&index<128&&index!=currentProgram){currentProgram=index;updateProgramButton();}}
                if(queuedProgram>=0&&playingReady&&now>=programSelectAt&&pendingMessage==null){int psel=queuedProgram;queuedProgram=-1;requestGroup=-1;selectNow(psel,now);}
                if(requestGroup>=0){
                    if((requestGroup==1?pgGen:glGen)!=requestBase)finishRequest(true);
                    else if(wall>=requestDeadline)finishRequest(false);
                }else if(channel>=0){
                    if(pendingMessage!=null&&now>=pendingAt)request(pendingGroup,now);
                    else if(pendingMessage==null&&needProgram&&now>=programSelectAt){needProgram=false;request(1,now);}
                    else if(pendingMessage==null&&needGlobal&&playingReady){needGlobal=false;request(0,now);}
                }
                if(changed&&requestGroup<0)rebuildPage();
                if(audioStatus!=null)audioStatus.setText(pcm.stats());
                if(status!=null){
                    String speed="";
                    if(lastWall>0&&wall-lastWall>=200){double percent=100.0*(now-lastEmu)/(wall-lastWall);speed=" | RT "+Math.round(percent)+"%";}
                    status.setText(message+" | "+connection+" | IN "+midiNotes.get()+" ch "+(lastMidiChannel+1)+" | NOTE "+sentNotes.get()+" | UART "+nativeDrainedBytes()+" | drops "+nativeMidiDrops()+speed);
                    lastWall=wall;lastEmu=now;
                }
                setEnabledState();
            }
            handler.postDelayed(this,250);
        }
    };
    @Override protected String[] getArguments(){
        String b=getFilesDir().getAbsolutePath();
        return new String[]{"korgprop","-rompath",b+"/roms","-samplerate","48000","-video","none","-sound","sdl","-volume","0","-noreadconfig","-skip_gameinfo",
            "-nvram_directory",b+"/nvram","-cfg_directory",b+"/cfg","-input_directory",b+"/inp","-state_directory",b+"/sta"};
    }
    @Override protected void main(){nativeInitMidi();bridgeReady=true;pcm.start();try{super.main();}finally{pcm.stop();playingReady=false;bridgeReady=false;}}
    private int dp(int x){return (int)(x*getResources().getDisplayMetrics().density+.5f);}
    private LinearLayout vertical(){LinearLayout x=new LinearLayout(this);x.setOrientation(LinearLayout.VERTICAL);return x;}
    private TextView label(String t,int size,int color){
        TextView x=new TextView(this);x.setText(t);x.setTextSize(size);x.setTextColor(color);x.setPadding(dp(6),dp(3),dp(6),dp(3));return x;
    }
    private Button btn(String t,Runnable r,boolean editor){
        Button b=new Button(this);b.setText(t);b.setAllCaps(false);b.setTextSize(15);
        b.setMinHeight(dp(38));b.setTextColor(INK);b.setBackgroundColor(LIGHT);
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.setMargins(dp(2),dp(2),dp(2),dp(2));b.setLayoutParams(lp);
        b.setOnClickListener(v->r.run());if(editor)editButtons.add(b);return b;
    }
    private void side(LinearLayout v,String name,Runnable r){Button b=btn(name,r,false);b.setBackgroundColor(0xff374044);b.setTextColor(Color.WHITE);v.addView(b);}
    private void section(String s){TextView t=label(s,17,INK);t.setBackgroundColor(MID);body.addView(t);}
    private void row(LinearLayout parent,String name,String value,Runnable r,boolean editable){
        LinearLayout row=new LinearLayout(this);row.setGravity(Gravity.CENTER_VERTICAL);
        TextView l=label(name,15,INK);row.addView(l,new LinearLayout.LayoutParams(0,-2,1.3f));
        Button b=btn(value,r,editable);row.addView(b,new LinearLayout.LayoutParams(0,-2,1));
        parent.addView(row,new LinearLayout.LayoutParams(-1,-2));
    }
    private void setEnabledState(){boolean enabled=playingReady&&!busy()&&queuedProgram<0&&nativeClockMs()>=programSelectAt;for(Button b:editButtons)b.setEnabled(enabled);}
    private void openPage(String name){page=name;rebuildPage();}
    private boolean isPage(FirmwareProtocol.Param p){
        if(p.group==0)return page.equals("SCALE");
        if(!p.active(program))return false;
        String s=p.section,t=p.sub;
        switch(page){
            case "BASIC":return (s.equals("Program Common")&&!t.startsWith("EG")&&!t.startsWith("LFO"))||t.equals("OSC Common")||s.equals("Controller Assignment");
            case "OSC1":return p.slot==1||t.startsWith("OSC1 Basic");
            case "OSC2":return p.slot==2||t.startsWith("OSC2 Basic");
            case "PITCH":return s.equals("Waveform Generator")&&!t.equals("OSC Common")&&!t.startsWith("OSC1 Basic")&&!t.startsWith("OSC2 Basic")||p.id==640;
            case "SHAPE":return s.equals("Wave Shape");
            case "MIXER":return s.equals("Mixer");
            case "FILTER":return s.equals("Filter");
            case "AMP":return s.equals("Amplitude");
            case "LFO":return s.equals("Program Common")&&t.startsWith("LFO");
            case "EG":return s.equals("Program Common")&&t.startsWith("EG");
            case "EFFECTS":return s.equals("Effects and Output")||s.equals("Performance Editor")&&p.id!=640;
            case "SCALE":return p.id==26||p.id==27;
            default:return false;
        }
    }
    private FirmwareProtocol.Param param(int id){for(FirmwareProtocol.Param p:params)if(p.group==1&&p.id==id)return p;return null;}
    private void field(FirmwareProtocol.Param p,String label){
        if(p==null)return;
        byte[] raw=p.group==1?program:global;
        Integer value=p.read(raw);
        if(value==null)return; // Never show an invented readback.
        row(body,label==null?p.name:label,p.text(value),()->editParam(p),true);
    }
    private void editParam(FirmwareProtocol.Param p){
        if(!playingReady||busy())return;
        byte[] raw=p.group==1?program:global;Integer val=p.read(raw);
        if(val==null)return;
        int gen=p.group==1?pgGen:glGen;
        if(p.choices.length==p.max-p.min+1){
            new AlertDialog.Builder(this).setTitle(p.name).setSingleChoiceItems(p.choices,val-p.min,(d,i)->{
                d.dismiss();apply(p,i+p.min,gen);
            }).setNegativeButton("Cancel",null).show();return;
        }
        LinearLayout l=vertical();l.setPadding(dp(20),dp(14),dp(20),dp(12));
        TextView v=label(p.text(val),22,INK);l.addView(v);
        SeekBar s=new SeekBar(this);s.setMax(p.max-p.min);s.setProgress(val-p.min);l.addView(s);
        s.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            @Override public void onProgressChanged(SeekBar bar,int progress,boolean user){v.setText(p.text(progress+p.min));}
            @Override public void onStartTrackingTouch(SeekBar bar){}
            @Override public void onStopTrackingTouch(SeekBar bar){}
        });
        new AlertDialog.Builder(this).setTitle(p.name).setView(l).setNegativeButton("Cancel",null)
            .setPositiveButton("Apply",(d,w)->apply(p,s.getProgress()+p.min,gen)).show();
    }
    private void apply(FirmwareProtocol.Param p,int value,int gen){
        if(gen!=(p.group==1?pgGen:glGen)||!p.active(program)){updateStatus("Program changed; reopen parameter");return;}
        begin(FirmwareProtocol.parameter(channel,p.group,p.id,value),p.group,p.id==154?850:450,p,value,null);
    }
    private void number(String name,int initial,int min,int max,java.util.function.IntConsumer action){
        String[] values=new String[max-min+1];for(int i=0;i<values.length;i++)values[i]=Integer.toString(i+min);
        new AlertDialog.Builder(this).setTitle(name).setSingleChoiceItems(values,initial-min,(d,i)->{d.dismiss();action.accept(i+min);rebuildPage();}).setNegativeButton("Cancel",null).show();
    }
    private String slotName(int p){return String.format(Locale.US,"%s%02d",p<64?"A":"B",p%64);}
    private void updateProgramButton(){if(programButton!=null)programButton.setText(slotName(queuedProgram>=0?queuedProgram:currentProgram)+"  SELECT SOUND");}
    private void selectNow(int p,long now){panic();if(!push(FirmwareProtocol.select(channel,p))){updateStatus("Program command queue full");return;}currentProgram=p;programSelectAt=now+800;program=null;needProgram=true;updateProgramButton();updateStatus("Selected "+slotName(p)+"; waiting for name");rebuildPage();}
    private void selectProgram(int p){if(!playingReady){updateStatus("Firmware starting; choose sound after boot");return;}queuedProgram=(p+128)%128;updateProgramButton();}
    private void stepProgram(int delta){selectProgram((queuedProgram>=0?queuedProgram:currentProgram)+delta);}
    private void chooseProgram(){
        String[] names=new String[128];for(int i=0;i<128;i++)names[i]=String.format(Locale.US,"%s%02d",i<64?"A":"B",i%64);
        new AlertDialog.Builder(this).setTitle("Select original program").setSingleChoiceItems(names,currentProgram,(d,i)->{
            d.dismiss();selectProgram(i);
        }).setNegativeButton("Cancel",null).show();
    }
    private File soundDir(){File d=new File(getFilesDir(),"user-programs");d.mkdirs();return d;}
    private void saveSound(){
        if(program==null||busy()){updateStatus("No confirmed program to save");return;}
        final byte[] raw=program.clone();EditText input=new EditText(this);input.setSingleLine(true);input.setText(FirmwareProtocol.name(raw));
        new AlertDialog.Builder(this).setTitle("Write user sound").setView(input).setNegativeButton("Cancel",null)
        .setPositiveButton("Save",(d,w)->{
            String name=input.getText().toString().trim();
            if(name.isEmpty()||name.length()>64||name.contains("/")||name.contains("\\")||name.equals(".")||name.equals("..")){updateStatus("Invalid sound name");return;}
            File f=new File(soundDir(),name+".kprop");
            Runnable save=()->{try{
                File temp=new File(soundDir(),".write.tmp");try(FileOutputStream o=new FileOutputStream(temp)){o.write(raw);o.getFD().sync();}
                if(!temp.renameTo(f))throw new IOException("Rename failed");updateStatus("Sound saved: "+name);
            }catch(IOException e){updateStatus("Save failed: "+e.getMessage());}};
            if(f.exists())new AlertDialog.Builder(this).setTitle("Replace "+name+"?").setNegativeButton("Cancel",null).setPositiveButton("Replace",(a,b)->save.run()).show();else save.run();
        }).show();
    }
    private void loadSound(){
        if(!playingReady||busy()){updateStatus("Wait for firmware readback");return;}
        File[] files=soundDir().listFiles((dir,n)->n.endsWith(".kprop"));
        if(files==null||files.length==0){updateStatus("No saved user sounds");return;}
        Arrays.sort(files,Comparator.comparing(File::getName));String[] names=new String[files.length];
        for(int i=0;i<files.length;i++)names[i]=files[i].getName().replaceFirst("\\.kprop$","");
        new AlertDialog.Builder(this).setTitle("Load user sound").setItems(names,(d,i)->{
            try{
                byte[] raw=new byte[FirmwareProtocol.PROGRAM_SIZE];
                try(DataInputStream in=new DataInputStream(new FileInputStream(files[i]))){in.readFully(raw);if(in.read()!=-1)throw new IOException("Wrong size");}
                panic();begin(FirmwareProtocol.programDump(channel,raw),1,1100,null,null,raw);
            }catch(IOException e){updateStatus("Load failed: "+e.getMessage());}
        }).setNegativeButton("Cancel",null).show();
    }
    private void rebuildPage(){
        if(body==null)return;
        body.removeAllViews();editButtons.clear();
        if(programLabel!=null)programLabel.setText(program==null?"Original Prophecy":FirmwareProtocol.name(program));updateProgramButton();
        if(page.equals("PLAY")){
            section("Portamento");
            field(param(640),"Portamento ON/OFF");field(param(174),"Time (0–99)");field(param(173),"Mode");field(param(175),"Velocity control");
            section("Performance");
            row(body,"Transpose",Integer.toString(transpose),()->number("Transpose",transpose,-12,12,v->{panic();transpose=v;}),false);
            row(body,"Octave",Integer.toString(octave),()->number("Octave",octave,-3,3,v->{panic();octave=v;}),false);
            field(param(320),"Attack Time");field(param(322),"Decay Time");field(param(325),"Sustain Level");field(param(326),"Release Time");
        }else if(page.equals("MIDI")){
            section("MIDI Input");
            row(body,"Input channel",inputChannel<0?"OMNI":Integer.toString(inputChannel+1),()->{String[] a=new String[17];a[0]="OMNI (all channels)";for(int i=1;i<=16;i++)a[i]="Channel "+i;new AlertDialog.Builder(this).setTitle("MIDI input").setSingleChoiceItems(a,inputChannel+1,(d,i)->{panic();inputChannel=i-1;d.dismiss();rebuildPage();}).setNegativeButton("Cancel",null).show();},false);
            body.addView(label("USB MIDI auto-connect. CC1 / CC2 / CC11 and pressure blocked at input. Sustain and pitch bend retained.",15,INK));
            body.addView(btn("Reconnect MIDI",()->{panic();closeMidi();chooseMidi();},false));
        }else if(page.equals("PANEL")){
            section("Original hardware panel");
            String[] labels={"PAGE DOWN","PAGE UP","CURSOR <","CURSOR >","VALUE -","VALUE +","ENTER","EXIT"};
            for(int i=0;i<labels.length;i++){final int bit=i;body.addView(btn(labels[i],()->panel(1,bit),false));}
            body.addView(btn("PERFORM / EDIT",()->panel(0,1),false));
            body.addView(btn("WRITE (hardware)",()->panel(0,0),false));
            body.addView(btn("GLOBAL (hardware)",()->panel(4,4),false));
        }else{
            if(program==null)body.addView(label("Awaiting original firmware. If the LCD asks for confirmation, use PANEL.",16,INK));
            else{
                String last="";int count=0;
                for(FirmwareProtocol.Param p:params){
                    if(!isPage(p)||p.read(p.group==1?program:global)==null)continue;
                    String section=p.sub+(p.slot>0?" / OSC"+p.slot:"");
                    if(!section.equals(last)){section(section);last=section;}
                    field(p,null);count++;
                }
                if(count==0)body.addView(label("No verified readback for this section / active oscillator.",16,INK));
                if(page.equals("SCALE")&&global==null)body.addView(label("Global tuning not confirmed. Press READ.",15,INK));
            }
        }
        setEnabledState();
    }
    private void panel(int row,int bit){
        if(!bridgeReady||!nativePanelPulse(row,bit)){updateStatus("Panel not available");return;}
        // Hardware buttons may edit the current buffer. Force an explicit refresh afterward.
        if(playingReady&&!busy())handler.postDelayed(()->{if(!busy()){needProgram=true;needGlobal=true;}},700);
    }
    private void buildUI(){
        LinearLayout root=new LinearLayout(this);root.setOrientation(LinearLayout.HORIZONTAL);root.setBackgroundColor(DARK);
        LinearLayout left=vertical();left.setPadding(dp(4),dp(4),dp(4),dp(4));
        left.addView(label("SILVETON\nMOSS",20,Color.WHITE));side(left,"PROG",()->openPage("PLAY"));
        side(left,"WRITE",()->saveSound());side(left,"LOAD",()->loadSound());side(left,"PANEL",()->openPage("PANEL"));
        root.addView(left,new LinearLayout.LayoutParams(dp(110),-1));
        LinearLayout middle=vertical();middle.setBackgroundColor(PAPER);
        programLabel=label("Original Prophecy",20,LIGHT);programLabel.setBackgroundColor(INK);middle.addView(programLabel);
        LinearLayout programs=new LinearLayout(this);
        Button prev=btn("PREV",()->stepProgram(-1),false);programs.addView(prev,new LinearLayout.LayoutParams(dp(80),dp(44)));
        programButton=btn("A00  SELECT SOUND",()->chooseProgram(),false);programs.addView(programButton,new LinearLayout.LayoutParams(0,dp(44),1));
        Button next=btn("NEXT",()->stepProgram(1),false);programs.addView(next,new LinearLayout.LayoutParams(dp(80),dp(44)));middle.addView(programs);
        lcd=label("",15,LIGHT);lcd.setTypeface(android.graphics.Typeface.MONOSPACE);lcd.setBackgroundColor(INK);middle.addView(lcd);
        status=label(message,12,INK);middle.addView(status);
        audioStatus=label("Audio starting",12,INK);middle.addView(audioStatus);
        ScrollView scroll=new ScrollView(this);body=vertical();body.setPadding(dp(6),0,dp(6),0);scroll.addView(body);middle.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        keyboard=new LinearLayout(this);String[] keys={"C","C#","D","D#","E","F","F#","G","G#","A","A#","B","C"};
        for(int i=0;i<keys.length;i++){
            int n=60+i;Button b=btn(keys[i],()->{},false);b.setTextSize(12);
            b.setBackgroundColor(keys[i].contains("#")?INK:LIGHT);if(keys[i].contains("#"))b.setTextColor(LIGHT);
            b.setOnTouchListener((v,e)->{if(e.getActionMasked()==MotionEvent.ACTION_DOWN)note(n,100,true);else if(e.getActionMasked()==MotionEvent.ACTION_UP||e.getActionMasked()==MotionEvent.ACTION_CANCEL){note(n,0,false);v.performClick();}return true;});
            keyboard.addView(b,new LinearLayout.LayoutParams(0,dp(44),1));
        }
        middle.addView(keyboard);
        HorizontalScrollView bar=new HorizontalScrollView(this);tabs=new LinearLayout(this);
        for(String name:pages){Button b=btn(name,()->openPage(name),false);tabs.addView(b,new LinearLayout.LayoutParams(-2,dp(42)));}
        bar.addView(tabs);middle.addView(bar);
        root.addView(middle,new LinearLayout.LayoutParams(0,-1,1));
        LinearLayout right=vertical();right.setPadding(dp(4),dp(4),dp(4),dp(4));
        side(right,"PANIC",()->panic());side(right,"ENTER",()->panel(1,6));side(right,"READ",()->{if(!busy()){needProgram=true;needGlobal=true;updateStatus("Reading firmware");}});
        side(right,"PITCH",()->openPage("PITCH"));side(right,"SCALE",()->openPage("SCALE"));side(right,"MIDI",()->openPage("MIDI"));
        right.addView(label("48 kHz\nMONO",15,Color.WHITE));root.addView(right,new LinearLayout.LayoutParams(dp(95),-1));
        mLayout.addView(root,new android.widget.RelativeLayout.LayoutParams(-1,-1));rebuildPage();
    }
    @Override protected void onCreate(Bundle state){
        super.onCreate(state);if(mBrokenLibraries||mLayout==null)return;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        try{params=FirmwareProtocol.loadManifest(getAssets().open("deep_editor_manifest.tsv"));}catch(IOException e){message="Editor manifest error: "+e.getMessage();}
        buildUI();manager=(MidiManager)getSystemService(Context.MIDI_SERVICE);
        if(manager!=null){manager.registerDeviceCallback(devices,handler);chooseMidi();}handler.post(monitor);
    }
    @Override protected void onPause(){panic();pcm.pause();super.onPause();}
    @Override protected void onResume(){super.onResume();pcm.resume();}
    @Override protected void onDestroy(){destroyed=true;pcm.stop();handler.removeCallbacksAndMessages(null);if(manager!=null)manager.unregisterDeviceCallback(devices);closeMidi();super.onDestroy();}
}
