// Reads EndingPlan.redrawJson (ours, MIT): the prompts yue2_outro.h uses for checking that each section sings its own
// words and for drawing a singing outro again.
#pragma once
#include "pipeline.h"
#include "request.h"
#include "yyjson.h"

#include <string>

template <typename Encode>
static void yue2_load_redraw_plan(const std::string & json, int outro_from, Yue2Cot cot, Encode encode) {
    yyjson_doc * doc = yyjson_read(json.data(), json.size(), 0);
    if (!doc) {
        fprintf(stderr, "[Ending] the redraw plan could not be read: no section checks\n");
        return;
    }
    yyjson_val * root   = yyjson_doc_get_root(doc);
    auto         prompt = [&](yyjson_val * v) {
        std::vector<int> ids;
        const char *     text = yyjson_get_str(v);
        Yue2Request      r;
        request_init(&r);
        if (text && *text && request_parse_json(&r, text)) {
            std::vector<int> abc = encode(r.abc);
            ids                  = yue2_build_prompt_ids(encode, cot, r.style, r.lyrics, &abc);
        }
        return ids;
    };
    if (yue2_outro_start > 0) {
        yue2_outro_prompt        = prompt(yyjson_obj_get(root, "outro"));
        yue2_outro_rested_prompt = prompt(yyjson_obj_get(root, "rested"));
        yue2_outro_from          = outro_from;
        fprintf(stderr, "[Ending] short outro prompt: %zu tokens (%zu without the last notes), music from %.1f s\n",
                yue2_outro_prompt.size(), yue2_outro_rested_prompt.size(), outro_from / 25.0);
    }
    size_t       i, n;
    yyjson_val * item;
    yyjson_arr_foreach(yyjson_obj_get(root, "sections"), i, n, item) {
        Yue2SectionCheck s;
        s.prompt = prompt(yyjson_obj_get(item, "request"));
        s.unsung = prompt(yyjson_obj_get(item, "unsung"));
        s.from   = yyjson_get_int(yyjson_obj_get(item, "from"));
        s.to     = yyjson_get_int(yyjson_obj_get(item, "to"));
        s.back   = yyjson_get_int(yyjson_obj_get(item, "back"));
        s.words  = yyjson_get_int(yyjson_obj_get(item, "words"));
        if (s.prompt.empty() || s.from < 0 || s.to <= s.from || s.back < 1) {
            yue2_sections.clear();
            break;
        }
        yue2_sections.push_back(std::move(s));
    }
    fprintf(stderr, "[Ending] %zu sung sections will be checked for their own words\n", yue2_sections.size());
    yue2_ask          = yyjson_get_bool(yyjson_obj_get(root, "ask"));
    const char * redo = yyjson_get_str(yyjson_obj_get(root, "redo"));  // a finished song's tokens
    if (redo && *redo) {
        std::vector<int> codes;
        if (pipeline_parse_tokens(redo, &codes)) {
            for (int code : codes) yue2_redo_tokens.push_back(code + YUE2_CODEC_OFFSET);
        }
        yue2_redo_ending = yyjson_get_bool(yyjson_obj_get(root, "new_ending"));
        yue2_outro_seed  = 7919 * (int64_t) yyjson_get_int(yyjson_obj_get(root, "variant"));  // another fix each time
        fprintf(stderr, "[Ending] %s a finished song of %.1f s\n", yue2_redo_ending ? "a new outro for" : "fixing", codes.size() / 25.0);
    }
    yyjson_doc_free(doc);
}
