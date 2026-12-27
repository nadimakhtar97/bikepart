import com.ibm.icu.lang.UCharacter;
import com.ibm.icu.text.Normalizer2;
import com.ibm.icu.util.VersionInfo;
import java.util.StringJoiner;

/** Generate numeric JSON so neither source encoding nor locale can change the tables. */
public class GenerateNfkc {
    public static void main(String[] args) {
        if (!VersionInfo.ICU_VERSION.toString().equals("76.1.0.0") ||
            !UCharacter.getUnicodeVersion().toString().equals("16.0.0.0"))
            throw new IllegalStateException("Expected ICU4J 76.1 / Unicode 16.0");

        var nfkd = Normalizer2.getNFKDInstance();
        var nfc = Normalizer2.getNFCInstance();
        var decompositions = new StringJoiner(",", "{", "}");
        var classes = new StringJoiner(",", "{", "}");
        var pairs = new StringJoiner(",", "{", "}");
        for (int cp = 0; cp <= Character.MAX_CODE_POINT; cp++) {
            String key = "\"" + cp + "\":";
            int ccc = UCharacter.getCombiningClass(cp);
            if (ccc != 0) classes.add(key + ccc);
            String expanded = nfkd.getDecomposition(cp);
            if (expanded != null)
                decompositions.add(key + java.util.Arrays.toString(expanded.codePoints().toArray()));

            // Only reversible canonical pairs compose. This includes Hangul and
            // excludes compatibility mappings and canonical composition exclusions.
            String raw = nfc.getRawDecomposition(cp);
            if (raw == null || raw.codePointCount(0, raw.length()) != 2) continue;
            int a = raw.codePointAt(0), b = raw.codePointBefore(raw.length());
            if (nfc.composePair(a, b) == cp) pairs.add("\"" + a + "," + b + "\":" + cp);
        }
        System.out.print("{\"decompose\":" + decompositions + ",\"ccc\":" + classes +
            ",\"compose\":" + pairs + "}");
    }
}
