import cmn.l6java.midi.L6MIDIJava.L6MIDIJava;
public class SplitTest {
  public static void main(String[] a) throws Exception {
    L6MIDIJava.Static_Init(0);
    L6MIDIJava m = new L6MIDIJava(new L6MIDIJava.MIDIListener(){ public void OnMIDIEvent(byte[] b){} });
    System.out.println("open=" + m.Open("Fake USB MIDI ", "Fake USB MIDI"));
    m.SendSysex(new byte[]{(byte)0xF0,0,1,0x0C,1,0,1,0x05}, true);
    m.SendSysex(new byte[]{1,2,3,4,(byte)0xF7}, true);
    m.SendSysex(new byte[]{(byte)0xF0,0x11,(byte)0xF7,(byte)0xF0,0x22,(byte)0xF7}, true);
    Thread.sleep(300);
    System.exit(0);
  }
}
