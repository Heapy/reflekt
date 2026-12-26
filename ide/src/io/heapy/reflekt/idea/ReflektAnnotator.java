package io.heapy.reflekt.idea;

import com.intellij.lang.annotation.AnnotationHolder;
import com.intellij.lang.annotation.Annotator;
import com.intellij.lang.annotation.HighlightSeverity;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.util.TextRange;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

public final class ReflektAnnotator implements Annotator {
    @Override public void annotate(PsiElement element, AnnotationHolder holder) {
        if (!(element instanceof PsiFile file)) return;
        String root = file.getProject().getBasePath();
        VirtualFile source = file.getVirtualFile();
        if (root == null || source == null || !source.getPath().startsWith(root + "/")) return;
        VirtualFile report = LocalFileSystem.getInstance().findFileByPath(root + "/build/reports/reflekt.tsv");
        if (report == null) return;
        Document doc = PsiDocumentManager.getInstance(file.getProject()).getDocument(file);
        if (doc == null) return;
        String prefix = source.getPath().substring(root.length() + 1) + "\t";
        try {
            String content = new String(report.contentsToByteArray(), StandardCharsets.UTF_8);
            if (!content.contains(prefix)) return;
            String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(doc.getText().getBytes(StandardCharsets.UTF_8)));
            for (String row : content.split("\n")) {
                if (!row.startsWith(prefix)) continue;
                String[] parts = row.split("\t", 5);
                if (parts.length != 5 || !hash.equals(parts[1])) continue;
                int line = Integer.parseInt(parts[2]) - 1;
                int column = Integer.parseInt(parts[3]) - 1;
                if (line < 0 || line >= doc.getLineCount() || column < 0) continue;
                int start = doc.getLineStartOffset(line) + column;
                int end = doc.getLineEndOffset(line);
                if (start >= end) continue;
                String operation = parts[4].split(" ", 2)[0];
                String text = doc.getText(new TextRange(start, end));
                int pos = text.indexOf(operation);
                if (pos >= 0) start += pos;
                end = Math.min(end, start + Math.max(1, operation.length()));
                var severity = parts[4].contains("unsupported operation")
                    ? HighlightSeverity.WARNING : HighlightSeverity.WEAK_WARNING;
                holder.newAnnotation(severity, "Reflekt: " + parts[4]).range(new TextRange(start, end)).create();
            }
        } catch (IOException | NoSuchAlgorithmException | NumberFormatException ignored) {
            // A missing or incomplete report must not disrupt editor analysis.
        }
    }
}
