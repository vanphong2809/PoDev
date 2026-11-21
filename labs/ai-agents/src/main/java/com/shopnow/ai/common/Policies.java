package com.shopnow.ai.common;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** Đọc tài liệu chính sách ShopNow (src/main/resources/policies) và tách theo mục "## ". */
public final class Policies {

    /** Một mục chính sách: tài liệu nào, tiêu đề mục, nội dung. */
    public record Section(String doc, String docTitle, String heading, String text) {
        public String id() {
            return doc + "#" + heading.toLowerCase().replaceAll("[^\\p{L}\\p{N}]+", "-");
        }
    }

    public static final List<String> DOCS = List.of("doi-tra", "giao-hang", "hoan-tien", "bao-hanh");

    private Policies() {
    }

    public static String raw(String doc) {
        try (InputStream in = Policies.class.getResourceAsStream("/policies/" + doc + ".md")) {
            if (in == null) {
                throw new IllegalArgumentException("Không có tài liệu " + doc);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static List<Section> sections() {
        List<Section> out = new ArrayList<>();
        for (String doc : DOCS) {
            String title = "";
            String heading = null;
            StringBuilder body = new StringBuilder();
            for (String line : raw(doc).split("\n")) {
                if (line.startsWith("# ")) {
                    title = line.substring(2).trim();
                } else if (line.startsWith("## ")) {
                    if (heading != null) {
                        out.add(new Section(doc, title, heading, body.toString().trim()));
                    }
                    heading = line.substring(3).trim();
                    body.setLength(0);
                } else if (heading != null) {
                    body.append(line).append('\n');
                }
            }
            if (heading != null) {
                out.add(new Section(doc, title, heading, body.toString().trim()));
            }
        }
        return out;
    }
}
