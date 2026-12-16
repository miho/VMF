import demo.stock.Inventory;
import eu.mihosoft.vmf.protobuf.VMFProtobuf;
import eu.mihosoft.vmf.runtime.core.ModelRegistry;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

public final class Editor {
    public static void main(String[] args) throws Exception {
        var codec = new VMFProtobuf(new ModelRegistry(List.of(Inventory.type().reflect().allTypes())));
        for (int i = 1; i < args.length; i++) {
            var path = Path.of(args[i]);
            boolean reject = path.getFileName().toString().startsWith("reject-");
            Inventory stock;
            try {
                stock = codec.read(Inventory.class, Files.readAllBytes(path));
            } catch (IllegalArgumentException ex) {
                if (reject && ex.getMessage().contains("variant 3")) continue;
                throw ex;
            }
            if (reject || stock.getSelected() == null || stock.getSelected() != stock.getItems().get(0))
                throw new AssertionError(path);
            stock.setCount(stock.getCount() + 1);
            Files.write(Path.of(args[0]).resolve(path.getFileName()), codec.write(stock));
        }
    }
}
