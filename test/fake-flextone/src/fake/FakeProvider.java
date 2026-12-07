package fake;
import javax.sound.midi.*;
import javax.sound.midi.spi.MidiDeviceProvider;
import java.util.*;

/** Test-only fake "USB MIDI Interface" with a pretend Flextone II on the other end. */
public class FakeProvider extends MidiDeviceProvider {
    static class Info extends MidiDevice.Info { Info(String n){ super(n,"fake","fake test port","1"); } }
    static final Info IN = new Info("Fake USB MIDI"), OUT = new Info("Fake USB MIDI ");
    static final List<Receiver> listeners = Collections.synchronizedList(new ArrayList<Receiver>());
    static final StringBuilder log = new StringBuilder();

    static void deliver(byte[] b) {
        try {
            MidiMessage m;
            if ((b[0]&0xFF)==0xF0) { SysexMessage s=new SysexMessage(); s.setMessage(b,b.length); m=s; }
            else { ShortMessage s=new ShortMessage(); s.setMessage(b[0]&0xFF,b.length>1?b[1]:0,b.length>2?b[2]:0); m=s; }
            for (Receiver r : listeners.toArray(new Receiver[0])) r.send(m,-1);
        } catch(Exception e){ e.printStackTrace(); }
    }

    static class Dev implements MidiDevice {
        final Info info; boolean open;
        Dev(Info i){info=i;}
        public Info getDeviceInfo(){return info;}
        public void open(){open=true;} public void close(){open=false;} public boolean isOpen(){return open;}
        public long getMicrosecondPosition(){return -1;}
        public int getMaxReceivers(){return info==OUT?-1:0;}
        public int getMaxTransmitters(){return info==IN?-1:0;}
        public Receiver getReceiver(){ return new Receiver(){
            public void close(){}
            public void send(MidiMessage m,long t){
                byte[] b=m.getMessage();
                StringBuilder sb=new StringBuilder("APP->AMP:");
                for(byte x:b) sb.append(String.format(" %02X",x&0xFF));
                System.err.println(sb); log.append(sb).append('\n');
                if(b.length>=8 && (b[0]&0xFF)==0xF0 && b[1]==0 && b[2]==1 && b[3]==0x0C && b[4]==1 && b[5]==0){
                    byte[] raw=new byte[71];
                    byte[] name="FAKE FLEXTONE".getBytes();
                    for(int k=0;k<16;k++) raw[55+k]=(byte)(k<name.length?name[k]:' ');
                    raw[0]=1; raw[6]=0x40; raw[9]=0x30;
                    byte[] msg=new byte[8+142+1];
                    msg[0]=(byte)0xF0; msg[1]=0; msg[2]=1; msg[3]=0x0C; msg[4]=1; msg[5]=1; msg[6]=1; msg[7]=0;
                    for(int k=0;k<71;k++){ msg[8+2*k]=(byte)((raw[k]>>4)&0xF); msg[9+2*k]=(byte)(raw[k]&0xF); }
                    msg[msg.length-1]=(byte)0xF7;
                    final byte[] reply=msg;
                    new Thread(){ public void run(){ try{Thread.sleep(40);}catch(Exception e){} deliver(reply);} }.start();
                }
                if(b.length==6 && (b[1]&0xFF)==0x7E && b[3]==6 && b[4]==1){
                    // Flextone II identity reply: Line 6 (00 01 0C), family 0000, member 0x0200, version "0220"
                    deliver(new byte[]{(byte)0xF0,0x7E,0x00,0x06,0x02,0x00,0x01,0x0C,0x00,0x00,0x00,0x02,'0','2','2','0',(byte)0xF7});
                }
            }};}
        public List<Receiver> getReceivers(){return new ArrayList<Receiver>();}
        public Transmitter getTransmitter(){ return new Transmitter(){
            Receiver r;
            public void setReceiver(Receiver x){ listeners.clear(); r=x; listeners.add(x);} 
            public Receiver getReceiver(){return r;} public void close(){listeners.remove(r);} };}
        public List<Transmitter> getTransmitters(){return new ArrayList<Transmitter>();}
    }
    public MidiDevice.Info[] getDeviceInfo(){ return new MidiDevice.Info[]{IN,OUT}; }
    public MidiDevice getDevice(MidiDevice.Info i){ if(i==IN||i==OUT) return new Dev((Info)i); throw new IllegalArgumentException(); }
}
