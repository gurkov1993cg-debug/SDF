// SPDX-License-Identifier: BSD-3-Clause
package org.mamedev.mame;
import android.media.*;
import android.os.Build;

final class AndroidPcm {
    private static native int nativePull(short[] interleaved);
    private static native long[] nativeStats();
    private static native void nativeClear();
    private volatile boolean stopped=false,paused=false;
    volatile String status="AudioTrack starting";
    volatile long written=0;
    private Thread worker;
    void start(){stopped=false;paused=false;worker=new Thread(this::run,"Silveton-PCM");worker.start();}
    void pause(){paused=true;}
    void resume(){paused=false;}
    void stop(){stopped=true;if(worker!=null)worker.interrupt();}
    String stats(){
        long[] p=nativeStats();if(p==null||p.length!=5)return status;
        return status+" | PCM "+p[0]+" peak "+p[1]+" | out "+written+" | lost "+p[2]+" | sink "+(p[4]!=0?"OPEN":"CLOSED");
    }
    private void run(){
        AudioTrack track=null;
        try{
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_AUDIO);
            final int min=AudioTrack.getMinBufferSize(48000,AudioFormat.CHANNEL_OUT_STEREO,AudioFormat.ENCODING_PCM_16BIT);
            if(min<=0)throw new IllegalStateException("48k stereo buffer error "+min);
            AudioTrack.Builder b=new AudioTrack.Builder()
                .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                .setAudioFormat(new AudioFormat.Builder().setSampleRate(48000).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                .setTransferMode(AudioTrack.MODE_STREAM).setBufferSizeInBytes(Math.max(min,4096));
            if(Build.VERSION.SDK_INT>=26)b.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY);
            track=b.build();
            if(track.getState()!=AudioTrack.STATE_INITIALIZED)throw new IllegalStateException("AudioTrack not initialized");
            track.setVolume(1.0f);
            short[] samples=new short[480*2];
            boolean active=false;
            status="AudioTrack 48k ready";
            while(!stopped){
                if(paused){
                    if(active){track.pause();track.flush();active=false;nativeClear();}
                    Thread.sleep(8);continue;
                }
                int frames=nativePull(samples);
                if(frames<=0){Thread.sleep(1);continue;}
                if(!active){track.play();active=true;}
                int offset=0,limit=frames*2;
                while(offset<limit&&!stopped&&!paused){
                    int w=track.write(samples,offset,limit-offset,AudioTrack.WRITE_BLOCKING);
                    if(w<0)throw new IllegalStateException("AudioTrack write "+w);
                    if(w==0){Thread.sleep(1);continue;}
                    offset+=w;written+=w/2;
                }
                status="AudioTrack 48k playing";
            }
        }catch(InterruptedException ignored){}catch(Exception e){status="AUDIO ERROR: "+e.getMessage();android.util.Log.e("SILVETON",status,e);}
        finally{
            if(track!=null){try{track.stop();}catch(Exception ignored){}track.release();}
        }
    }
}
