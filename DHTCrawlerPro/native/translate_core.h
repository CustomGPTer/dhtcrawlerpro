// Small C++ front end over Mozilla's Bergamot engine, shared by the Android JNI library and the test tool.
#pragma once
#include <memory>
#include <string>
#include <vector>
namespace dhtc {
struct Engine;
Engine* load(const std::string& model, const std::string& lex, const std::string& vocab, std::string& error);
std::vector<std::string> translate(Engine& e, const std::vector<std::string>& texts);
void release(Engine* e);
}
