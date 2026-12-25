import com.praxis.orbit.input.*;
class Noise {
 public static void main(String[] args) {
  var m=VoiceMatch.INSTANCE;
  var a=new float[]{1,0};
  if(m.score(a,a)<VoiceMatch.MIN_SCORE || m.score(a,new float[]{0,1})>=VoiceMatch.MIN_SCORE || m.score(a,new float[]{0,0})>=VoiceMatch.MIN_SCORE) throw new AssertionError();
  System.out.println("V01 3 vector controls pass");
  for(String s:new String[]{"(mumbling)","[sound of a car]","(footsteps)","(kitchen clatter)","(clears throat)","[typing]"})if(!WhisperNoiseLabels.INSTANCE.strip(s).isEmpty())System.out.println("miss "+s);
  System.out.println(WhisperNoiseLabels.INSTANCE.strip("[noise] Nearly done."));
 }
}
