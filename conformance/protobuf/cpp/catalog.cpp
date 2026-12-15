// An ordinary Protobuf client. Only the generated message types are needed.
#include "eu/mihosoft/vmf/portable/documents/model.pb.h"
#include "eu/mihosoft/vmf/portable/generics/model.pb.h"

#include <cmath>
#include <cstdint>
#include <fstream>
#include <iostream>

using eu::mihosoft::vmf::portable::documents::Catalog;

int main(int argc, char** argv) {
    if (argc != 5) return 2;
    std::ifstream in(argv[1], std::ios::binary);
    Catalog catalog;
    if (!in || !catalog.ParseFromIstream(&in)) {
        std::cerr << "Cannot parse catalog\n";
        return 1;
    }

    if (catalog.title() != "Workshop" || !catalog.has_active() || catalog.active()
        || !catalog.has_count() || catalog.count() != 0
        || !catalog.has_optional() || catalog.optional() != 0
        || !catalog.has_ratio() || !std::signbit(catalog.ratio())
        || catalog.serial() != 9007199254740993LL || catalog.serials_size() != 4
        || catalog.serials(0) != INT64_MIN || catalog.serials(3) != INT64_MAX
        || catalog.tags_size() != 2 || catalog.tags(0) != u8"µm" || !catalog.tags(1).empty()
        || catalog.main().items_size() != 1 || !catalog.main().items(0).has_tool()) {
        std::cerr << "Missing presence, scalar, packed value or Tool variant\n";
        return 1;
    }
    auto* tool = catalog.mutable_main()->mutable_items(0)->mutable_tool();
    if (tool->size() != 17 || tool->_vmf_id() != "1" || catalog.favorite() != tool->_vmf_id()
        || catalog.highlights_size() != 2 || catalog.highlights(0) != tool->_vmf_id()
        || catalog.highlights(1) != tool->_vmf_id()) {
        std::cerr << "Reference identity mismatch\n";
        return 1;
    }

    tool->set_size(23);
    auto* part = catalog.mutable_main()->add_items()->mutable_part();
    part->set_code("CPP-1");
    part->set__vmf_id("2");
    catalog.set_favorite(part->_vmf_id());
    catalog.set_title("Workshop / C++");
    catalog.set_active(true);
    catalog.clear_optional();

    std::ofstream out(argv[2], std::ios::binary);
    if (!out || !catalog.SerializeToOstream(&out) || !out.flush()) return 1;
    std::cout << "C++ read the VMF catalog, edited the tool and added a referenced part.\n";

    std::ifstream input(argv[3], std::ios::binary);
    eu::mihosoft::vmf::portable::generics::CodeSlot slot;
    if (!input || !slot.ParseFromIstream(&input) || slot.history_size() != 3
        || slot.history(0)._vmf_id() != "1" || slot.history(1).has__vmf_id()
        || slot.history(2)._vmf_ref() != "1" || slot.value()._vmf_ref() != "1") {
        std::cerr << "Shared immutable value lost its identity\n";
        return 1;
    }
    // Edit the single definition and move it after its first reference.
    slot.mutable_history(0)->set_name("ruby");
    slot.mutable_history()->SwapElements(0, 2);
    std::ofstream reply(argv[4], std::ios::binary);
    if (!reply || !slot.SerializeToOstream(&reply) || !reply.flush()) return 1;
    std::cout << "C++ preserved a distinct equal value and sent a forward alias.\n";
}
