package com.example.orderservice.Service;

import com.aliyun.oss.ClientException;
import com.aliyun.oss.OSSException;
import com.example.orderservice.Mapper.MallUserMapper;
import com.example.orderservice.client.OssAvatarStore;
import com.example.orderservice.security.MallPrincipal;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Locale;
import java.util.UUID;

@Service
public class AvatarService {
    private static final Logger log = LoggerFactory.getLogger(AvatarService.class);
    static final int MAX_UPLOAD_BYTES = 2 * 1024 * 1024;
    private static final int MAX_INPUT_EDGE = 2048;
    private static final int MAX_AVATAR_EDGE = 512;
    private final MallUserMapper users;
    private final OssAvatarStore storage;

    public AvatarService(MallUserMapper users, OssAvatarStore storage) {
        this.users = users;
        this.storage = storage;
    }

    public boolean enabled() {
        return storage.enabled();
    }

    public void replace(MallPrincipal user, MultipartFile file) {
        requireStorage();
        var account = users.findById(user.userId());
        if (account == null || account.credentialsVersion() != user.credentialsVersion()) {
            throw new AccountService.Problem(HttpStatus.UNAUTHORIZED, "LOGIN_REQUIRED", "请重新登录");
        }
        byte[] avatar = normalize(file);
        String key = "avatars/" + UUID.randomUUID() + ".jpg";
        try {
            storage.put(key, avatar);
        } catch (OSSException | ClientException e) {
            log.warn("头像上传到 OSS 失败 type={}", e.getClass().getSimpleName());
            throw storageUnavailable();
        }
        // 先存新头像，再用条件更新切换引用。并发上传失败时只清理自己刚写的对象。
        if (users.changeAvatar(user.userId(), user.credentialsVersion(), account.avatarKey(), key) != 1) {
            deleteAvatar(key);
            throw new AccountService.Problem(HttpStatus.CONFLICT, "AVATAR_CHANGED", "账号信息已更新，请刷新后重试");
        }
        deleteAvatar(account.avatarKey());
    }

    public byte[] read(String userId) {
        requireStorage();
        var account = users.findById(userId);
        if (account == null || !avatarKey(account.avatarKey())) {
            throw new AccountService.Problem(HttpStatus.NOT_FOUND, "AVATAR_NOT_FOUND", "尚未上传头像");
        }
        try {
            return storage.get(account.avatarKey());
        } catch (OSSException | ClientException | IOException e) {
            log.warn("从 OSS 读取头像失败 type={}", e.getClass().getSimpleName());
            throw storageUnavailable();
        }
    }

    private void requireStorage() {
        if (!enabled()) {
            throw new AccountService.Problem(HttpStatus.SERVICE_UNAVAILABLE, "AVATAR_STORAGE_DISABLED", "头像存储暂未配置");
        }
    }

    private void deleteAvatar(String key) {
        if (!avatarKey(key)) return;
        try {
            storage.delete(key);
        } catch (OSSException | ClientException e) {
            log.warn("旧头像保留在 OSS，等待清理 objectKey={}", key);
        }
    }

    static boolean avatarKey(String key) {
        return key != null && key.matches("avatars/[0-9a-f-]{36}\\.jpg");
    }

    static byte[] normalize(MultipartFile file) {
        if (file.isEmpty()) throw invalidImage();
        if (file.getSize() > MAX_UPLOAD_BYTES) {
            throw new AccountService.Problem(HttpStatus.PAYLOAD_TOO_LARGE, "AVATAR_TOO_LARGE", "头像最多 2 MB");
        }
        try (var raw = file.getInputStream(); var input = ImageIO.createImageInputStream(raw)) {
            var readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) throw invalidImage();
            var reader = readers.next();
            try {
                reader.setInput(input, true, true);
                var format = reader.getFormatName().toLowerCase(Locale.ROOT);
                int width = reader.getWidth(0);
                int height = reader.getHeight(0);
                if ((!format.equals("jpeg") && !format.equals("png")) || width < 1 || height < 1
                        || width > MAX_INPUT_EDGE || height > MAX_INPUT_EDGE) {
                    throw invalidImage();
                }
                return toJpeg(reader.read(0), width, height);
            } finally {
                reader.dispose();
            }
        } catch (IOException | IllegalArgumentException e) {
            throw invalidImage();
        }
    }

    private static byte[] toJpeg(BufferedImage source, int width, int height) throws IOException {
        double scale = Math.min(1.0, (double) MAX_AVATAR_EDGE / Math.max(width, height));
        var output = new BufferedImage(Math.max(1, (int) (width * scale)), Math.max(1, (int) (height * scale)),
                BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = output.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            graphics.drawImage(source, 0, 0, output.getWidth(), output.getHeight(), Color.WHITE, null);
        } finally {
            graphics.dispose();
        }
        var bytes = new ByteArrayOutputStream();
        if (!ImageIO.write(output, "jpeg", bytes)) throw new IOException("No JPEG encoder");
        return bytes.toByteArray();
    }

    private static AccountService.Problem invalidImage() {
        return new AccountService.Problem(HttpStatus.BAD_REQUEST, "INVALID_AVATAR", "请选择最长边不超过 2048 像素的 JPG 或 PNG 图片");
    }

    private static AccountService.Problem storageUnavailable() {
        return new AccountService.Problem(HttpStatus.BAD_GATEWAY, "AVATAR_STORAGE_UNAVAILABLE", "头像存储暂时不可用");
    }
}
