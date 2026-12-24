import com.fasterxml.jackson.databind.ObjectMapper;
import demo.stock.Inventory;
import eu.mihosoft.vmf.jackson.VMFJacksonModule;
import probe.plant.Panel;
import eu.mihosoft.vmf.jackson.VMFJournalCodec;
import eu.mihosoft.vmf.runtime.core.journal.JournalBinding;
import eu.mihosoft.vmf.runtime.core.journal.JournalReplayer;
import eu.mihosoft.vmf.protobuf.VMFProtobuf;
import eu.mihosoft.vmf.protobuf.VMFJournalProtobuf;
import eu.mihosoft.vmf.runtime.core.ModelRegistry;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

public final class Editor {
    public static void main(String[] args) throws Exception {
        if (args[0].equals("--segments")) {
            Segments.run(Path.of(args[1]), args[2]);
            return;
        }
        if (args[0].equals("--encode")) {
            for (int i = 1; i < args.length; i += 2) {
                var bytes = VMFJournalProtobuf.write(VMFJournalCodec.read(Files.readString(Path.of(args[i]))));
                Files.write(Path.of(args[i + 1]), bytes);
                Files.writeString(Path.of(args[i + 1] + ".json"), VMFJournalCodec.write(VMFJournalProtobuf.read(bytes)));
            }
            return;
        }
        if (args[0].equals("--replay")) {
            var codec = new VMFProtobuf(new ModelRegistry(List.of(Panel.type().reflect().allTypes())));
            var checkpoint = codec.read(Panel.class, Files.readAllBytes(Path.of(args[1])));
            var binding = JournalBinding.forModel("Panel", 1, Panel.class).withWirePropertyNames();
            var journal = args[4].endsWith(".pb")
                    ? VMFJournalProtobuf.read(Files.readAllBytes(Path.of(args[4])))
                    : VMFJournalCodec.read(Files.readString(Path.of(args[4])));
            var result = JournalReplayer.replay(checkpoint, binding, args[2], Long.parseLong(args[3]), journal);
            Files.write(Path.of(args[5]), codec.write(result));
            if (args.length > 6) {
                var mapper = new ObjectMapper().registerModule(VMFJacksonModule.newInstance()
                        .withModelWireTypeAliases(Panel.class).withReferences(true));
                mapper.writeValue(Path.of(args[6]).toFile(), result);
            }
            return;
        }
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
