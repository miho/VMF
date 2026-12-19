// An application built with one revision of the schema, using only standard Protobuf.
#include "demo/stock/model.pb.h"
#include "probe/plant/model.pb.h"
#include "journal-v1.pb.h"

#include <filesystem>
#include <fstream>
#include <iostream>
#include <string>

// Consume the replay result as ordinary data. A v1 writer must retain the unknown location field.
static int edit_panel(const char* source, const char* destination) {
    std::ifstream input(source, std::ios::binary);
    probe::plant::Panel panel;
    if (!input || !panel.ParseFromIstream(&input) || panel.id() != "panel" || panel.gauges_size() != 2 ||
        panel.gauges(0).id() != "gauge-0" || panel.gauges(1).id() != "gauge-1") return 6;
#ifdef SECOND_REVISION
    if (panel.location() != "line-2" || panel.gauges(0).height_mm() != 3.45 ||
        panel.gauges(1).height_mm() != 1.25) return 7;
    panel.mutable_gauges(0)->set_height_mm(-0.0);
#else
    if (panel.gauges(0).level_mm() != 3.45 || panel.gauges(1).level_mm() != 1.25) return 7;
    panel.mutable_gauges(0)->set_level_mm(-0.0);
#endif
    std::ofstream output(destination, std::ios::binary);
    return output && panel.SerializeToOstream(&output) && output.flush() ? 0 : 8;
}

// Inspect a simulation edit with generated messages alone. The VMF peers perform replay.
static int read_journal(const char* source) {
    std::ifstream input(source, std::ios::binary);
    vmf::journal::v1::Journal journal;
    if (!input || !journal.ParseFromIstream(&input) || journal.version() != 1 ||
        journal.model() != "Panel" || journal.base_sequence() != 40 || journal.frames_size() != 1) return 9;
    const auto& frame = journal.frames(0);
    if (frame.sequence() != 41 || frame.edits_size() != 2) return 10;
    const auto& edit = frame.edits(1);
    return edit.kind() == vmf::journal::v1::Edit::SET && edit.target() == "gauge-0" &&
           edit.property() == "reading" && edit.after_size() == 1 &&
           edit.after(0).double_value() == 3.45 ? 0 : 11;
}

int main(int argc, char** argv) {
    if (argc == 3 && std::string(argv[1]) == "--journal") return read_journal(argv[2]);
    if (argc == 4 && std::string(argv[1]) == "--panel") return edit_panel(argv[2], argv[3]);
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
