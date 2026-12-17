package com.veqxoo.liteforge;

import android.os.Environment;
import android.os.Handler;
import android.os.Looper;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import javax.xml.parsers.DocumentBuilderFactory;

// Appends accounts to /storage/emulated/0/Accounts/Accounts.xlsx (real xlsx, no deps).
public final class AccountSheet {

    public static final String RELATIVE_PATH = "Accounts/Accounts.xlsx";
    private static final String SHEET = "xl/worksheets/sheet1.xml";
    private static final String[] HEADER = {"UID", "Pass", "2Fa", "Cookies"};

    private static final Object LOCK = new Object();
    private static final ExecutorService IO = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static volatile String lastError = "";

    private AccountSheet() {}

    public interface Callback {
        void onDone(boolean ok, String message);
    }

    public static File file() {
        return new File(Environment.getExternalStorageDirectory(), RELATIVE_PATH);
    }

    public static String lastError() {
        return lastError;
    }

    public static void appendAsync(String uid, String password, String twofa,
                                   String cookies, Callback callback) {
        final String fUid = uid == null ? "" : uid;
        final String fPass = password == null ? "" : password;
        final String f2fa = twofa == null ? "" : twofa;
        final String fCookies = cookies == null ? "" : cookies;
        IO.execute(() -> {
            boolean ok = false;
            String message;
            try {
                ok = append(fUid, fPass, f2fa, fCookies);
                message = ok ? "saved · " + RELATIVE_PATH : "xlsx not written · " + lastError;
            } catch (Throwable error) {
                message = "xlsx failed · " + error.getClass().getSimpleName() + ": " + error.getMessage();
                lastError = message;
            }
            final boolean done = ok;
            final String text = message;
            if (callback != null) {
                MAIN.post(() -> callback.onDone(done, text));
            }
        });
    }

    public static List<String[]> rows() {
        return rows(file());
    }

    public static List<String[]> rows(File target) {
        synchronized (LOCK) {
            return readRows(target);
        }
    }

    // Deletes every row whose UID (first token) is in ids, in one atomic rewrite.
    public static int remove(Set<String> ids) {
        return remove(file(), ids);
    }

    public static int remove(File target, Set<String> ids) {
        if (ids == null || ids.isEmpty()) return 0;
        Set<String> keys = new HashSet<>();
        for (String id : ids) {
            if (id == null) continue;
            String key = id.trim().split("\\|")[0].trim();
            if (!key.isEmpty()) keys.add(key);
        }
        if (keys.isEmpty()) return 0;
        synchronized (LOCK) {
            List<String[]> rows = readRows(target);
            if (rows.size() <= 1) return 0;
            List<String[]> kept = new ArrayList<>();
            kept.add(rows.get(0));
            int removed = 0;
            for (int i = 1; i < rows.size(); i++) {
                String[] row = rows.get(i);
                String key = row != null && row.length > 0 && row[0] != null
                        ? row[0].trim().split("\\|")[0].trim() : "";
                if (!key.isEmpty() && keys.contains(key)) {
                    removed++;
                    continue;
                }
                kept.add(row);
            }
            if (removed == 0) return 0;
            try {
                writeRows(target, kept);
                lastError = "";
                return removed;
            } catch (Throwable error) {
                lastError = error.getClass().getSimpleName() + ": " + error.getMessage();
                return 0;
            }
        }
    }

    public static boolean append(String uid, String password, String twofa, String cookies) {
        return append(file(), uid, password, twofa, cookies);
    }

    public static boolean append(File target, String uid, String password, String twofa,
                                 String cookies) {
        String id = uid == null ? "" : uid.trim();
        if (id.isEmpty()) {
            lastError = "empty uid";
            return false;
        }
        synchronized (LOCK) {
            List<String[]> rows = readRows(target);
            if (rows.isEmpty()) rows.add(HEADER.clone());
            boolean updated = false;
            for (int i = 1; i < rows.size(); i++) {
                String[] row = rows.get(i);
                if (row == null || row.length == 0) continue;
                if (id.equals(row[0] == null ? "" : row[0].trim())) {
                    rows.set(i, new String[]{id, clean(password), clean(twofa), clean(cookies)});
                    updated = true;
                    break;
                }
            }
            if (!updated) {
                rows.add(new String[]{id, clean(password), clean(twofa), clean(cookies)});
            }
            try {
                writeRows(target, rows);
                lastError = "";
                return true;
            } catch (Throwable error) {
                lastError = error.getClass().getSimpleName() + ": " + error.getMessage();
                return false;
            }
        }
    }

    private static String clean(String value) {
        return value == null ? "" : value;
    }

    private static List<String[]> readRows(File target) {
        List<String[]> rows = new ArrayList<>();
        if (!target.exists() || target.length() == 0) return rows;
        try (ZipFile zip = new ZipFile(target)) {
            ZipEntry entry = zip.getEntry(SHEET);
            if (entry == null) return rows;
            Document doc;
            try (InputStream in = zip.getInputStream(entry)) {
                DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
                factory.setNamespaceAware(true);
                doc = factory.newDocumentBuilder().parse(in);
            }
            NodeList rowNodes = doc.getElementsByTagNameNS("*", "row");
            for (int i = 0; i < rowNodes.getLength(); i++) {
                Node rowNode = rowNodes.item(i);
                if (!(rowNode instanceof Element)) continue;
                Element row = (Element) rowNode;
                List<String> values = new ArrayList<>();
                NodeList children = row.getChildNodes();
                for (int j = 0; j < children.getLength(); j++) {
                    Node child = children.item(j);
                    if (!(child instanceof Element)) continue;
                    Element cell = (Element) child;
                    int col = columnIndex(cell.getAttribute("r"));
                    if (col < 0) col = values.size();
                    while (values.size() <= col) values.add("");
                    values.set(col, cellText(cell));
                }
                if (!values.isEmpty()) {
                    String[] arr = new String[HEADER.length];
                    for (int k = 0; k < arr.length; k++) {
                        arr[k] = k < values.size() && values.get(k) != null ? values.get(k) : "";
                    }
                    rows.add(arr);
                }
            }
        } catch (Throwable error) {
            lastError = "read failed · " + error.getClass().getSimpleName();
            return new ArrayList<>();
        }
        return rows;
    }

    private static int columnIndex(String ref) {
        if (ref == null || ref.isEmpty()) return -1;
        int col = 0;
        int letters = 0;
        for (int i = 0; i < ref.length(); i++) {
            char c = ref.charAt(i);
            if (c >= 'A' && c <= 'Z') {
                col = col * 26 + (c - 'A' + 1);
                letters++;
            } else if (c >= 'a' && c <= 'z') {
                col = col * 26 + (c - 'a' + 1);
                letters++;
            } else {
                break;
            }
        }
        return letters == 0 ? -1 : col - 1;
    }

    private static String cellText(Element cell) {
        NodeList texts = cell.getElementsByTagNameNS("*", "t");
        if (texts.getLength() > 0) {
            StringBuilder builder = new StringBuilder();
            for (int i = 0; i < texts.getLength(); i++) {
                builder.append(texts.item(i).getTextContent());
            }
            return builder.toString();
        }
        NodeList values = cell.getElementsByTagNameNS("*", "v");
        if (values.getLength() > 0) return values.item(0).getTextContent();
        String text = cell.getTextContent();
        return text == null ? "" : text;
    }

    private static void writeRows(File target, List<String[]> rows) throws IOException {
        File dir = target.getParentFile();
        if (dir != null && !dir.exists() && !dir.mkdirs()) {
            throw new IOException("cannot create " + dir.getAbsolutePath());
        }
        File temp = new File(dir, target.getName() + ".tmp");
        try (ZipOutputStream zip = new ZipOutputStream(new FileOutputStream(temp), StandardCharsets.UTF_8)) {
            put(zip, "[Content_Types].xml",
                    "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
                            + "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">"
                            + "<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>"
                            + "<Default Extension=\"xml\" ContentType=\"application/xml\"/>"
                            + "<Override PartName=\"/xl/workbook.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml\"/>"
                            + "<Override PartName=\"/xl/worksheets/sheet1.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml\"/>"
                            + "</Types>");
            put(zip, "_rels/.rels",
                    "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
                            + "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">"
                            + "<Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument\" Target=\"xl/workbook.xml\"/>"
                            + "</Relationships>");
            put(zip, "xl/workbook.xml",
                    "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
                            + "<workbook xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\" "
                            + "xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\">"
                            + "<sheets><sheet name=\"accounts\" sheetId=\"1\" r:id=\"rId1\"/></sheets></workbook>");
            put(zip, "xl/_rels/workbook.xml.rels",
                    "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
                            + "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">"
                            + "<Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet\" Target=\"worksheets/sheet1.xml\"/>"
                            + "</Relationships>");
            put(zip, SHEET, sheetXml(rows));
        }
        if (target.exists() && !target.delete()) {
            throw new IOException("cannot replace " + target.getName());
        }
        if (!temp.renameTo(target)) {
            try (FileInputStream in = new FileInputStream(temp);
                 FileOutputStream out = new FileOutputStream(target)) {
                byte[] buffer = new byte[8192];
                int n;
                while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
            }
            if (!temp.delete()) temp.deleteOnExit();
        }
    }

    private static void put(ZipOutputStream zip, String name, String content) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(content.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }

    private static String sheetXml(List<String[]> rows) {
        StringBuilder sheet = new StringBuilder();
        sheet.append("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>")
                .append("<worksheet xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\">")
                .append("<cols>")
                .append("<col min=\"1\" max=\"1\" width=\"20\" customWidth=\"1\"/>")
                .append("<col min=\"2\" max=\"2\" width=\"22\" customWidth=\"1\"/>")
                .append("<col min=\"3\" max=\"3\" width=\"34\" customWidth=\"1\"/>")
                .append("<col min=\"4\" max=\"4\" width=\"120\" customWidth=\"1\"/>")
                .append("</cols><sheetData>");
        for (int i = 0; i < rows.size(); i++) {
            String[] row = rows.get(i);
            int rowIndex = i + 1;
            sheet.append("<row r=\"").append(rowIndex).append("\">");
            for (int c = 0; c < HEADER.length; c++) {
                String value = c < row.length && row[c] != null ? row[c] : "";
                String ref = String.valueOf((char) ('A' + c)) + rowIndex;
                sheet.append("<c r=\"").append(ref).append("\" t=\"inlineStr\"><is><t xml:space=\"preserve\">")
                        .append(escapeXml(value))
                        .append("</t></is></c>");
            }
            sheet.append("</row>");
        }
        sheet.append("</sheetData></worksheet>");
        return sheet.toString();
    }

    private static String escapeXml(String value) {
        StringBuilder out = new StringBuilder(value.length() + 16);
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '&': out.append("&amp;"); break;
                case '<': out.append("&lt;"); break;
                case '>': out.append("&gt;"); break;
                case '"': out.append("&quot;"); break;
                case '\'': out.append("&apos;"); break;
                default:
                    if (c == '\t' || c == '\n' || c == '\r' || c >= 0x20) {
                        out.append(c);
                    }
                    break;
            }
        }
        return out.toString();
    }
}
