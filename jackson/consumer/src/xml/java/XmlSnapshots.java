import com.fasterxml.jackson.dataformat.xml.XmlMapper;

/** Compiled and run only on the XML consumer's classpath. */
public final class XmlSnapshots {
    public static void main(String[] args) throws Exception {
        PackagedSnapshots.verify(args, XmlMapper::new);
    }
}
