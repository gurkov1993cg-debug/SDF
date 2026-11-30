package org.mamedev.mame;
import java.util.*;
public final class FirmwareProtocolTest {
    public static void main(String[] args) throws Exception {
        byte[] p=FirmwareProtocol.parameter(5,1,174,-99);
        if(p.length!=11||(p[2]&255)!=0x35||(p[6]&255)!=46||(p[7]&255)!=1||(p[8]&255)!=29||(p[9]&255)!=127)throw new AssertionError("Parameter wire");
        byte[] raw=new byte[535];for(int i=0;i<raw.length;i++)raw[i]=(byte)(i*19);
        byte[] wire=FirmwareProtocol.programDump(5,raw);
        if(wire.length!=619||(wire[2]&255)!=0x35||(wire[618]&255)!=0xf7)throw new AssertionError("Dump size "+wire.length);
        for(int i=0;i<raw.length;i++){int g=6+i/7*8,k=i%7;int v=(wire[g+1+k]&127)|(((wire[g]>>k)&1)<<7);if(v!=(raw[i]&255))throw new AssertionError("Dump packing");}
        byte[] select=FirmwareProtocol.select(3,127);
        if((select[0]&255)!=0xb3||select[5]!=1||(select[6]&255)!=0xc3||select[7]!=63)throw new AssertionError("Bank select");
        if(args.length!=1)throw new AssertionError("Manifest path");
        java.util.List<FirmwareProtocol.Param> all=FirmwareProtocol.loadManifest(new java.io.FileInputStream(args[0]));
        for(int id:new int[]{173,174,175,640,154,26,27,320,322,326}){
            if(!all.stream().anyMatch(x->x.group==1&&x.id==id))throw new AssertionError("Missing param "+id);
        }
        System.out.println("Firmware protocol + manifest checks PASS: "+all.size()+" rows");
    }
}
