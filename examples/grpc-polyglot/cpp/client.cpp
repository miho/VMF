// A standard protoc client with no VMF runtime or hand-written message classes.
#include "workshop_service.grpc.pb.h"
#include <grpcpp/grpcpp.h>
#include <chrono>
#include <cmath>
#include <iostream>
#include <stdexcept>

using namespace eu::mihosoft::vmf::portable::documents;

static void require(bool ok, const std::string& detail) {
    if (!ok) throw std::runtime_error(detail);
}

static void check(const grpc::Status& status) {
    require(status.ok(), status.error_message());
}

static void verify(const Catalog& result, int size) {
    require(result.has_count() && result.count() == 0 && result.has_active() && !result.active()
            && result.has_optional() && result.optional() == 0
            && result.serial() == 9007199254740993LL && std::signbit(result.ratio()) && result.ratio() == 0,
            "Presence, signed zero or int64 changed");
    require(result.main().items_size() == 1 && result.main().items(0).has_tool(), "Missing tool");
    const auto& tool = result.main().items(0).tool();
    require(tool.size() == size && tool.has__vmf_id() && result.favorite() == tool._vmf_id()
            && result.highlights_size() == 2 && result.highlights(0) == tool._vmf_id()
            && result.highlights(1) == tool._vmf_id(), "Unexpected edit or broken references");
}

int main(int argc, char** argv) try {
    if (argc != 2) return 2;
    auto service = vmf::workshop::Workshop::NewStub(grpc::CreateChannel(argv[1], grpc::InsecureChannelCredentials()));
    Catalog request, reply;
    request.set_count(0);
    request.set_active(false);
    request.set_optional(0);
    request.set_serial(9007199254740993LL);
    request.set_ratio(-0.0);
    auto* tool = request.mutable_main()->add_items()->mutable_tool();
    tool->set_size(17);
    tool->set__vmf_id("from-cpp");
    request.set_favorite("from-cpp");
    request.add_highlights("from-cpp");
    request.add_highlights("from-cpp");

    grpc::ClientContext edit, watch, collect, exchange, adjust, reject;
    for (auto* context : {&edit, &watch, &collect, &exchange, &adjust, &reject})
        context->set_deadline(std::chrono::system_clock::now() + std::chrono::seconds(15));

    check(service->Edit(&edit, request, &reply));
    verify(reply, 18);

    auto updates = service->Watch(&watch, request);
    for (int size : {18, 19}) {
        require(updates->Read(&reply), "Missing server update");
        verify(reply, size);
    }
    require(!updates->Read(&reply), "Extra server update");
    check(updates->Finish());

    auto writer = service->Collect(&collect, &reply);
    require(writer->Write(request) && writer->Write(request) && writer->WritesDone(), "Collect failed");
    check(writer->Finish());
    verify(reply, 34);

    auto duplex = service->Exchange(&exchange);
    for (int size : {17, 23}) {
        tool->set_size(size);
        require(duplex->Write(request) && duplex->Read(&reply), "No duplex response");
        verify(reply, size + 1);
    }
    require(duplex->WritesDone() && !duplex->Read(&reply), "Unexpected duplex response");
    check(duplex->Finish());

    ItemVariant item, adjusted;
    item.mutable_tool()->set_size(17);
    check(service->Adjust(&adjust, item, &adjusted));
    require(adjusted.has_tool() && adjusted.tool().size() == 18, "Declared base type lost its variant");
    item.mutable_part()->set_code("wrong-kind");
    require(service->Adjust(&reject, item, &adjusted).error_code() == grpc::StatusCode::INVALID_ARGUMENT,
            "Expected the service to reject a non-tool variant");
    std::cout << "Generated C++ client verified all four RPC shapes and both accepted and rejected variants.\n";
    return 0;
} catch (const std::exception& error) {
    std::cerr << "C++ client: " << error.what() << '\n';
    return 1;
}
