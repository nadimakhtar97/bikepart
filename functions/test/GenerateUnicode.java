import com.ibm.icu.lang.UCharacter;
import com.ibm.icu.text.Normalizer2;
public class GenerateUnicode {
 static String quote(String s) {StringBuilder b=new StringBuilder("\""); for(char c:s.toCharArray()) {if(c=='"'||c=='\\')b.append('\\').append(c);else if(c<32)b.append(String.format("\\u%04x",(int)c));else b.append(c);}return b.append('"').toString();}
 public static void main(String[] args) {
 if(!UCharacter.getUnicodeVersion().toString().equals("16.0.0.0"))throw new IllegalStateException("Unicode mismatch");
 System.out.print("{\"icu\":\"76.1\",\"unicode\":\"16.0\",\"fold\":{"); boolean first=true;
 for(int cp=0;cp<=0x10ffff;cp++){if(cp>=0xd800&&cp<=0xdfff)continue;String s=new String(Character.toChars(cp)), f=UCharacter.foldCase(s,true);if(!s.equals(f)){if(!first)System.out.print(',');first=false;System.out.print(quote(s)+":"+quote(f));}}
 System.out.print("},\"cases\":["); first=true;
 for(String s:new String[]{"A\u0315\u0300","A\u0305\u0301","\u1100\u1161\u11a8","\u0344","\u0301\u0327","\u1e9b\u0323","Straße","STRASSE\u00a0","Σς","İIı"," ﬀ\u00a0Ａ ","தமிழ்","हिन्दी","Cafe\u0301","K","\u2003Hello\tWORLD\n"}){String n=Normalizer2.getNFKCInstance().normalize(s);n=UCharacter.foldCase(n,true);n=n.replaceAll("[\\p{javaWhitespace}\\p{Zs}]+"," ").trim();if(!first)System.out.print(',');first=false;System.out.print("["+quote(s)+","+quote(n)+"]");}
 System.out.print("]}");
 }
}
