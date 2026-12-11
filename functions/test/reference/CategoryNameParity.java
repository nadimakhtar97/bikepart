import com.ibm.icu.lang.UCharacter;
import com.ibm.icu.text.Normalizer2;
public class CategoryNameParity {
  static String quoted(String s) {
    StringBuilder out=new StringBuilder("\"");
    for(char c:s.toCharArray()) out.append(String.format("\\u%04x",(int)c));
    return out.append('"').toString();
  }
  public static void main(String[] args) {
    if(!com.ibm.icu.util.VersionInfo.ICU_VERSION.toString().equals("76.1.0.0")) throw new AssertionError("ICU version");
    System.out.println("["); boolean first=true;
    for(int c=0;c<128;c++) {
      if(!(c>=9&&c<=13||c>=32&&c<=126))continue;
      String input=" \tA"+(char)c+"B\r \n";
      String display=Normalizer2.getNFKCInstance().normalize(input).replaceAll("[\\u0009-\\u000D\\u0020\\u0085\\u00A0\\u1680\\u2000-\\u200A\\u2028\\u2029\\u202F\\u205F\\u3000]+", " ").replaceAll("^ +| +$", "");
      String key=UCharacter.foldCase(display,true);
      if(!first)System.out.println(",");first=false;
      System.out.print("  ["+quoted(input)+","+quoted(key)+"]");
    }
    System.out.println("\n]");
  }
}