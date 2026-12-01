// SPDX-License-Identifier: BSD-3-Clause
package org.mamedev.mame;
import java.io.*;
import java.util.*;

final class FirmwareProtocol {
    static final int PROGRAM_SIZE=535, GLOBAL_SIZE=574;
    static byte[] bytes(int... v){byte[] b=new byte[v.length];for(int i=0;i<v.length;i++)b[i]=(byte)v[i];return b;}
    static byte[] parameter(int ch,int group,int id,int value){
        return bytes(0xf0,0x42,0x30|(ch&15),0x41,0x41,group,id&127,(id>>7)&127,value&127,(value>>7)&127,0xf7);
    }
    static byte[] request(int ch,int group){return bytes(0xf0,0x42,0x30|(ch&15),0x41,group==1?0x10:0x0e,0,0xf7);}
    static byte[] select(int ch,int p){return bytes(0xb0|ch,0,0,0xb0|ch,32,p/64,0xc0|ch,p%64);}
    static byte[] programDump(int ch,byte[] raw){
        if(raw.length!=PROGRAM_SIZE)throw new IllegalArgumentException("Invalid program size");
        ByteArrayOutputStream o=new ByteArrayOutputStream();
        byte[] h=bytes(0xf0,0x42,0x30|ch,0x41,0x40,1);
        o.write(h,0,h.length);
        for(int off=0;off<raw.length;off+=7){
            int n=Math.min(7,raw.length-off),hi=0;
            for(int i=0;i<n;i++)hi|=((raw[off+i]&128)>>7)<<i;
            o.write(hi);for(int i=0;i<n;i++)o.write(raw[off+i]&127);
        }
        o.write(0xf7);return o.toByteArray();
    }
    static int generation(byte[] s){return s==null?0:(s[0]&255)|((s[1]&255)<<8)|((s[2]&255)<<16)|((s[3]&255)<<24);}
    static byte[] raw(byte[] s,int size){return s!=null&&s.length==size+4?Arrays.copyOfRange(s,4,s.length):null;}
    static String name(byte[] raw){
        if(raw==null)return "Waiting for firmware";
        StringBuilder s=new StringBuilder();for(int i=0;i<16;i++){int b=raw[i]&255;s.append(b>=32&&b<127?(char)b:' ');}
        return s.toString().trim();
    }
    static final String[][] OSC_SETS={
        {"std","std"},{"std","comb"},{"std","vpm"},{"std","mod"},
        {"comb","comb"},{"comb","vpm"},{"comb","mod"},{"vpm","vpm"},
        {"vpm","mod"},{"brass",""},{"reed",""},{"pluck",""}};
    static String oscModel(String section){
        switch(section){
            case "Std.OSC":return "std";case "Comb Filter OSC":return "comb";
            case "VPM OSC Carrier":case "VPM OSC Modulator":return "vpm";
            case "Mod.OSC":return "mod";case "Brass OSC":return "brass";
            case "Reed OSC":return "reed";case "Pluck OSC":return "pluck";default:return "";
        }
    }
    static final class Param {
        final int group,id,offset,min,max,shift,width,slot;
        final String section,sub,name,type,unit,model;
        final String[] choices;
        Param(String[] f,int slot,int offset){
            group=Integer.parseInt(f[1]);id=Integer.parseInt(f[2])|(slot<<12);
            section=f[3];sub=f[4];name=f[5];type=f[6];min=Integer.parseInt(f[7]);max=Integer.parseInt(f[8]);
            unit=f[9];choices=f[10].isEmpty()?new String[0]:f[10].split("\\|",-1);
            this.offset=offset;this.slot=slot;model=slot==0?"":oscModel(sub);
            shift=f.length>18&&!f[18].isEmpty()?Integer.parseInt(f[18]):0;
            width=f.length>19&&!f[19].isEmpty()?Integer.parseInt(f[19]):0;
        }
        boolean active(byte[] program){
            if(slot==0)return true;if(program==null)return false;
            int set=program[138]&255;
            return set<OSC_SETS.length && model.equals(OSC_SETS[set][slot-1])&&!model.isEmpty();
        }
        Integer read(byte[] raw){
            if(raw==null||offset<0||offset>=raw.length)return null;
            int n=raw[offset]&255;
            if(width>0){n=(n>>shift)&((1<<width)-1);if(type.equals("bipolar")&&(n&(1<<(width-1)))!=0)n-=1<<width;}
            else if(type.equals("bipolar")&&n>=128)n-=256;
            return n<min||n>max?null:n;
        }
        String text(Integer v){
            if(v==null)return "--";
            int i=v-min;
            return choices.length==max-min+1&&i>=0&&i<choices.length?choices[i]:v+(unit.isEmpty()?"":" "+unit);
        }
    }
    static List<Param> loadManifest(InputStream stream)throws IOException {
        List<String[]> rows=new ArrayList<>();
        try(BufferedReader r=new BufferedReader(new InputStreamReader(stream,java.nio.charset.StandardCharsets.UTF_8))){
            r.readLine();String line;
            while((line=r.readLine())!=null){
                String[] f=line.split("\t",-1);
                // The pinned TSV permits absent optional notes and bit-field columns.
                // Mandatory columns end at confidence (index 16).
                if(f.length<17)continue;
                if(f.length<20){
                    int len=f.length;f=Arrays.copyOf(f,20);Arrays.fill(f,len,20,"");
                }
                rows.add(f);
            }
        }
        Map<String,Integer> uses=new HashMap<>();
        for(String[] f:rows){
            if(f[6].equals("reserved")||f[11].isEmpty())continue;
            String k=f[1]+":"+ (f[3].equals("OSC-Specific Blocks")?f[4]+":":"")+f[11];
            uses.put(k,uses.getOrDefault(k,0)+1);
        }
        List<Param> result=new ArrayList<>();
        for(String[] f:rows){
            try{
                if(f[6].equals("reserved")||f[6].equals("ascii_char")||f[7].isEmpty()||f[8].isEmpty()||f[11].isEmpty())continue;
                int group=Integer.parseInt(f[1]),off=Integer.parseInt(f[11]),p=Integer.parseInt(f[2]);
                boolean osc=f[3].equals("OSC-Specific Blocks");
                if(!f[15].equals("verified_transport")&&!(osc&&f[15].equals("needs_exid_sweep")))continue;
                // Do not expose MIDI transport/global protection or unverified shared bits.
                if(group==0 && !(p==2||(p>=14&&p<=25)))continue;
                String k=f[1]+":"+(osc?f[4]+":":"")+f[11];
                if(uses.getOrDefault(k,0)>1&&(f.length<=19||f[19].isEmpty()))continue;
                if(osc){if(oscModel(f[4]).isEmpty())continue;result.add(new Param(f,1,172+off));result.add(new Param(f,2,220+off));}
                else result.add(new Param(f,0,off));
            }catch(RuntimeException ignored){/* no speculative parameter mapping */}
        }
        return result;
    }
}
