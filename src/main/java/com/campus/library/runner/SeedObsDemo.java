package com.campus.library.runner;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.campus.library.entity.Asset;
import com.campus.library.entity.DatasetSeedState;
import com.campus.library.mapper.AssetMapper;
import com.campus.library.mapper.DatasetSeedStateMapper;
import com.campus.library.service.ObsObjectStorage;
import com.campus.library.service.SeedDatasetService;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.LongStream;
import javax.imageio.ImageIO;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

@Component
class SeedObsDemo {

    private static final Logger log = LoggerFactory.getLogger(SeedObsDemo.class);
    private static final List<String> COVER_KEYS = LongStream.rangeClosed(101, 115)
            .mapToObj(bookId -> "private/books/" + bookId + "/cover.png")
            .toList();
    private static final String ATTACHMENT_KEY = "private/books/101/syllabus.pdf";

    private final ObjectProvider<ObsObjectStorage> storageProvider;
    private final AssetMapper assets;
    private final DatasetSeedStateMapper seedState;

    SeedObsDemo(ObjectProvider<ObsObjectStorage> storageProvider, AssetMapper assets, DatasetSeedStateMapper seedState) {
        this.storageProvider = storageProvider;
        this.assets = assets;
        this.seedState = seedState;
    }

    void upload() throws IOException {
        ObsObjectStorage storage = storageProvider.getIfAvailable();
        if (storage == null) {
            throw new IllegalStateException("--seed-obs-demo 需要先配置并启用 OBS");
        }
        DatasetSeedState state = seedState.selectById((short) 1);
        if (state == null || !SeedDatasetService.DATASET_VERSION.equals(state.getDatasetVersion())) {
            throw new IllegalStateException("--seed-obs-demo 需要当前版本的演示数据，请先使用 --seed 初始化");
        }

        List<String> keys = new ArrayList<>(COVER_KEYS);
        keys.add(ATTACHMENT_KEY);
        Map<String, Asset> byKey = assets.selectList(Wrappers.<Asset>lambdaQuery().in(Asset::getObjectKey, keys))
                .stream().collect(Collectors.toMap(Asset::getObjectKey, Function.identity()));
        for (int index = 0; index < COVER_KEYS.size(); index++) {
            requireAsset(byKey, COVER_KEYS.get(index), 101L + index, Asset.KIND_COVER, "image/png");
        }
        requireAsset(byKey, ATTACHMENT_KEY, 101L, Asset.KIND_ATTACHMENT, "application/pdf");

        int uploaded = 0;
        for (String key : keys) {
            if (storage.exists(key)) {
                continue;
            }
            Asset asset = byKey.get(key);
            boolean cover = Asset.KIND_COVER.equals(asset.getKind());
            byte[] body = cover ? coverPng(asset.getBookId()) : syllabusPdf();
            String disposition = cover ? null : "attachment; filename=software_engineering_syllabus.pdf";
            if (storage.createIfAbsent(key, body, asset.getContentType(), disposition)) {
                uploaded++;
            }
        }
        log.info("OBS 演示对象处理完成，上传 {} 个，保留已存在的 {} 个", uploaded, keys.size() - uploaded);
    }

    private static void requireAsset(Map<String, Asset> assets, String key, long bookId, String kind, String type) {
        Asset asset = assets.get(key);
        if (asset == null || asset.getBookId() != bookId || !kind.equals(asset.getKind())
                || !type.equals(asset.getContentType())) {
            throw new IllegalStateException("演示对象缺少匹配的素材元数据：" + key);
        }
    }

    private static byte[] coverPng(long bookId) throws IOException {
        BufferedImage image = new BufferedImage(240, 336, BufferedImage.TYPE_INT_RGB);
        Graphics2D drawing = image.createGraphics();
        try {
            drawing.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            drawing.setColor(Color.getHSBColor((bookId - 101) / 15f, 0.64f, 0.35f));
            drawing.fillRect(0, 0, image.getWidth(), image.getHeight());
            drawing.setColor(new Color(237, 232, 215));
            drawing.fillRect(22, 25, 196, 3);
            drawing.fillRect(22, 281, 196, 1);
            drawing.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 16));
            drawing.drawString("CAMPUS LIBRARY", 22, 60);
            drawing.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 74));
            drawing.drawString(Long.toString(bookId), 22, 176);
            drawing.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 13));
            drawing.drawString("DEMO COLLECTION", 22, 302);
        } finally {
            drawing.dispose();
        }
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        if (!ImageIO.write(image, "png", bytes)) {
            throw new IOException("无法生成 OBS 演示封面 PNG");
        }
        return bytes.toByteArray();
    }

    private static byte[] syllabusPdf() {
        String contents = """
                BT /F1 18 Tf 48 770 Td (Software Engineering - Demo Syllabus) Tj
                /F1 12 Tf 0 -32 Td (Campus Library Demo Collection - Book 101) Tj
                0 -28 Td (1. Requirements analysis) Tj
                0 -21 Td (2. Software design and implementation) Tj
                0 -21 Td (3. Testing and maintenance) Tj ET
                """;
        List<String> objects = List.of(
                "<< /Type /Catalog /Pages 2 0 R >>",
                "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
                "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] "
                        + "/Resources << /Font << /F1 4 0 R >> >> /Contents 5 0 R >>",
                "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>",
                "<< /Length " + contents.length() + " >>\nstream\n" + contents + "endstream");
        StringBuilder pdf = new StringBuilder("%PDF-1.4\n");
        List<Integer> offsets = new ArrayList<>();
        for (String object : objects) {
            offsets.add(pdf.length());
            pdf.append(offsets.size()).append(" 0 obj\n").append(object).append("\nendobj\n");
        }
        int xrefStart = pdf.length();
        int entryCount = offsets.size() + 1;
        pdf.append("xref\n0 ").append(entryCount).append("\n0000000000 65535 f \n");
        for (int offset : offsets) {
            pdf.append(String.format(Locale.ROOT, "%010d 00000 n \n", offset));
        }
        pdf.append("trailer\n<< /Size ").append(entryCount).append(" /Root 1 0 R >>\n")
                .append("startxref\n").append(xrefStart).append("\n%%EOF\n");
        return pdf.toString().getBytes(StandardCharsets.US_ASCII);
    }
}
