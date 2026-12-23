#pragma once
#include <string>

// backend_dir: folder with libggml-cpu-*.so variants (Android: nativeLibraryDir); empty = default search
void rc_init(const char *backend_dir);
// returns "" on success, otherwise an error text
std::string rc_load(const char *path, int n_ctx, int n_threads);
bool rc_loaded();
// grammar: GBNF text (root rule "root"); empty = free text
// on_piece (optional): called with each new piece of text as it is generated; return false to stop early
typedef bool (*rc_piece_cb)(const char *piece, int len, void *user);
std::string rc_generate(const std::string &prompt, int max_tokens, float temp, const std::string &grammar, std::string &err,
                        rc_piece_cb on_piece = nullptr, void *user = nullptr);
void rc_stop();
void rc_unload();
