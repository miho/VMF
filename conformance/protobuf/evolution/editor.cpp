// An application built with one revision of the schema, using only standard Protobuf.
#include "demo/stock/model.pb.h"

#include <filesystem>
#include <fstream>
#include <iostream>

int main(int argc, char** argv) {
    for (int i = 2; i < argc; ++i) {
        const auto name = std::filesystem::path(argv[i]).filename();
        std::ifstream input(argv[i], std::ios::binary);
        demo::stock::Inventory stock;
        if (!input || !stock.ParseFromIstream(&input) || stock.items_size() != 1) return 1;
        const auto& item = stock.items(0);
        // An unknown oneof parses successfully. The client must reject the missing alternative.
        if (name.string().rfind("reject-", 0) == 0) {
            if (item.value_case() != demo::stock::ItemVariant::VALUE_NOT_SET) return 2;
            continue;
        }
#ifdef SECOND_REVISION
        if (!item.has_item() && !item.has_sensor()) return 3;
        const auto& id = item.has_item() ? item.item().id() : item.sensor().id();
        const bool present = stock.has_label();
        const auto& label = stock.label();
#else
        if (!item.has_item()) return 3;
        const auto& id = item.item().id();
        const bool present = stock.has_name();
        const auto& label = stock.name();
#endif
        const bool cleared = stock._vmf_cleared_size() && stock._vmf_cleared(0) == 3;
        if (id.empty() || id != stock.selected() || !stock.has_count() ||
            present == cleared || (present && label != "bench")) {
            std::cerr << "Wrong reference, presence or renamed field in " << name << '\n';
            return 4;
        }
        stock.set_count(stock.count() + 1);
        std::ofstream out(std::filesystem::path(argv[1]) / name, std::ios::binary);
        if (!out || !stock.SerializeToOstream(&out) || !out.flush()) return 5;
    }
}
