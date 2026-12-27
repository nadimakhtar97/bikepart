// Uses the Android SDK apksig verifier directly; human-readable apksigner
// output varies across versions and signature schemes.
import com.android.apksig.ApkVerifier;
import java.io.File;
import java.security.MessageDigest;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

class VerifiedSigner {
    static String singleDigest(List<byte[]> certificates) throws Exception {
        if (certificates.size() != 1) {
            throw new IllegalArgumentException("Expected exactly one verified APK signing certificate");
        }
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(certificates.get(0)));
    }

    private static void reject(List<byte[]> certificates) throws Exception {
        try {
            singleDigest(certificates);
        } catch (IllegalArgumentException expected) {
            return;
        }
        throw new AssertionError("Multiple or missing certificates accepted");
    }

    public static void main(String[] args) throws Exception {
        if (args.length == 1 && args[0].equals("--self-test")) {
            if (!singleDigest(List.of(new byte[] {97, 98, 99})).equals(
                    "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad")) {
                throw new AssertionError("Unexpected certificate SHA-256");
            }
            reject(List.of());
            reject(List.of(new byte[] {1}, new byte[] {2}));
            System.out.println("VerifiedSigner single-cert tests passed");
            return;
        }
        if (args.length != 1) throw new IllegalArgumentException("Expected APK path");
        ApkVerifier.Result result = new ApkVerifier.Builder(new File(args[0])).build().verify();
        if (!result.isVerified() || result.isVerifiedUsingV31Scheme()) {
            throw new IllegalArgumentException("APK did not verify with one non-rotated signing identity");
        }
        List<byte[]> certificates = new ArrayList<>();
        for (X509Certificate certificate : result.getSignerCertificates()) {
            certificates.add(certificate.getEncoded());
        }
        System.out.println(singleDigest(certificates));
    }
}
