package locallink.qr;

import com.google.zxing.BinaryBitmap;
import com.google.zxing.RGBLuminanceSource;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;
import locallink.pairing.Invitation;
import locallink.transport.Control;
import locallink.transport.Node;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public class InviteWindowTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test public void desktopInvitationSurvivesQrScan() throws Exception {
        var root = temp.getRoot().toPath();
        try (var pc = Node.start(root, "ПК", "127.0.0.1", 0, true)) {
            var offer = new Control(root).call("invite");
            var image = InviteWindow.render(offer.get("code"), offer.get("addresses"));
            int n = image.getWidth();
            var pixels = new RGBLuminanceSource(n,n,image.getRGB(0,0,n,n,null,0,n));
            var result = new QRCodeReader().decode(new BinaryBitmap(new HybridBinarizer(pixels)));
            var scan = Invitation.parse(result.getText());
            assertEquals(offer.get("code"), scan.code);
            assertEquals(offer.get("addresses"), scan.address);
        }
    }

    @Test public void unrelatedAndInvalidQrCodesAreRejected() {
        for (String value : new String[]{"https://example.org", "LOCALLINK/1 PAIR 1234-5678-90AB-CDEF 256.0.0.1:45873",
                "LOCALLINK/1 PAIR 1234-5678-90AB-CDEF 10.1.1.1:65536", "LOCALLINK/1 PAIR 1234-5678-90AB-CDEF host:42"}) {
            assertThrows(IllegalArgumentException.class, () -> Invitation.parse(value));
        }
    }
}
