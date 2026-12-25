import com.praxis.orbit.input.WhisperSpeechGate;
class Pauses {
 public static void main(String[] args) {
  for(boolean guarded:new boolean[]{false,true}) {
   int splits=0, cases=0;
   for(int first:new int[]{12,24}) for(int pause:new int[]{9,10,11,12,13,14,15,16,17}){
    var g=new WhisperSpeechGate(guarded);
    boolean split=false;
    for(int n:new int[]{first,15,10}){
     for(int i=0;i<n;i++)g.observe(.02f,true);
     if(n!=10)for(int i=0;i<pause;i++){g.observe(0f,false);split|=g.getFinished();}
    }
    int tail=0;
    while(!g.getFinished() && tail<30){g.observe(0f,false);tail++;}
    if(tail>=30 || guarded && tail!=18)throw new AssertionError();
    if(split)splits++;
    cases++;
   }
   System.out.println("guarded="+guarded+" splits="+splits+"/"+cases);
  }
 }
}
