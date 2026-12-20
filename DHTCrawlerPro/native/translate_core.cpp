#include "translate_core.h"
#include "translator/byte_array_util.h"
#include "translator/parser.h"
#include "translator/response.h"
#include "translator/response_options.h"
#include "translator/service.h"
#include "translator/translation_model.h"
using namespace marian::bergamot;
namespace dhtc {
struct Engine { std::unique_ptr<BlockingService> service; std::shared_ptr<TranslationModel> model; };
// The settings Firefox uses for these models: greedy decoding with the lexical shortlist and int8 weights.
static std::string config(const std::string& model, const std::string& lex, const std::string& vocab) {
  return "models:\n  - " + model + "\nvocabs:\n  - " + vocab + "\n  - " + vocab +
         "\nshortlist:\n  - " + lex + "\n  - false\nbeam-size: 1\nnormalize: 1.0\nword-penalty: 0\n"
         "max-length-break: 128\nmini-batch-words: 1024\nworkspace: 128\nmax-length-factor: 2.0\nskip-cost: true\n"
         "cpu-threads: 0\nquiet: true\nquiet-translation: true\ngemm-precision: int8shiftAlphaAll\nalignment: soft\n";
}
Engine* load(const std::string& model, const std::string& lex, const std::string& vocab, std::string& error) {
  try {
    auto e = std::make_unique<Engine>();
    BlockingService::Config sc; sc.cacheSize = 0; sc.logger.level = "off";
    e->service = std::make_unique<BlockingService>(sc);
    auto options = parseOptionsFromString(config(model, lex, vocab), /*validate=*/false);
    e->model = std::make_shared<TranslationModel>(options, /*replicas=*/1);
    return e.release();
  } catch (const std::exception& ex) { error = ex.what(); } catch (...) { error = "Unknown engine error"; }
  return nullptr;
}
std::vector<std::string> translate(Engine& e, const std::vector<std::string>& texts) {
  std::vector<std::string> src(texts);
  std::vector<ResponseOptions> opts(src.size());
  auto responses = e.service->translateMultiple(e.model, std::move(src), opts);
  std::vector<std::string> out; out.reserve(responses.size());
  for (auto& r : responses) out.push_back(r.target.text);
  return out;
}
void release(Engine* e) { delete e; }
}
