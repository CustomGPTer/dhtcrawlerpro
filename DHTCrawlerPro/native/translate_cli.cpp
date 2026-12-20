// Test tool: translate_cli model lex vocab < lines  (one title per line)
#include "translate_core.h"
#include <chrono>
#include <iostream>
int main(int argc, char** argv) {
  if (argc < 4) { std::cerr << "usage: model lex vocab\n"; return 2; }
  std::string err; auto t0 = std::chrono::steady_clock::now();
  auto e = dhtc::load(argv[1], argv[2], argv[3], err);
  if (!e) { std::cerr << "load failed: " << err << "\n"; return 1; }
  auto t1 = std::chrono::steady_clock::now();
  std::vector<std::string> lines; std::string l; while (std::getline(std::cin, l)) lines.push_back(l);
  auto out = dhtc::translate(*e, lines);
  auto t2 = std::chrono::steady_clock::now();
  for (size_t i = 0; i < out.size(); i++) std::cout << lines[i] << "\t=> " << out[i] << "\n";
  std::cerr << "load ms " << std::chrono::duration_cast<std::chrono::milliseconds>(t1 - t0).count()
            << ", translate ms " << std::chrono::duration_cast<std::chrono::milliseconds>(t2 - t1).count() << "\n";
}
