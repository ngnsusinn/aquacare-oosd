package com.aquacare.iotdevice.infrastructure;

import com.aquacare.iotdevice.IotProperties;
import com.aquacare.iotdevice.application.OtaException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * Lưu trữ tệp nhị phân firmware đã ký trên volume cục bộ theo tên UUID nội bộ (chống path
 * traversal) và hỗ trợ ghi theo luồng giới hạn dung lượng (FR-DEV-003, -Xmx256m).
 */
@Component
public class FirmwareStorage {

  private static final Logger LOG = LoggerFactory.getLogger(FirmwareStorage.class);
  private static final int COPY_BUFFER_SIZE = 8192;

  private final Path rootDir;
  private final Path tempDir;
  private final long maxUploadBytes;

  public FirmwareStorage(IotProperties properties) {
    this.rootDir = Path.of(properties.ota().storageDir()).toAbsolutePath().normalize();
    this.tempDir = this.rootDir.resolve(".tmp").normalize();
    this.maxUploadBytes = properties.ota().maxUploadBytes();
  }

  public Path stageUpload(InputStream input) {
    ensureDirectories();
    Path tempFile = null;
    try {
      tempFile = Files.createTempFile(tempDir, "fw-", ".upload");
      long total = 0L;
      byte[] buffer = new byte[COPY_BUFFER_SIZE];
      try (OutputStream out = Files.newOutputStream(tempFile)) {
        int read;
        while ((read = input.read(buffer)) >= 0) {
          total += read;
          if (total > maxUploadBytes) {
            throw new OtaException(
                HttpStatus.PAYLOAD_TOO_LARGE,
                "FIRMWARE_TOO_LARGE",
                "Tệp firmware vượt quá giới hạn dung lượng cho phép.");
          }
          out.write(buffer, 0, read);
        }
      }
      return tempFile;
    } catch (OtaException ex) {
      deleteQuietly(tempFile);
      throw ex;
    } catch (IOException ex) {
      deleteQuietly(tempFile);
      throw new OtaException(
          HttpStatus.INTERNAL_SERVER_ERROR,
          "FIRMWARE_STORAGE_ERROR",
          "Không thể lưu tạm tệp firmware lên máy chủ.");
    }
  }

  public String commitRelease(UUID releaseId, Path tempFile) {
    ensureDirectories();
    Path target = resolveReleasePath(releaseId);
    try {
      try {
        Files.move(tempFile, target, StandardCopyOption.ATOMIC_MOVE);
      } catch (AtomicMoveNotSupportedException ex) {
        Files.move(tempFile, target, StandardCopyOption.REPLACE_EXISTING);
      }
      return releaseId + ".bin";
    } catch (IOException ex) {
      throw new OtaException(
          HttpStatus.INTERNAL_SERVER_ERROR,
          "FIRMWARE_STORAGE_ERROR",
          "Không thể hoàn tất lưu trữ tệp firmware.");
    }
  }

  public Path resolveExistingRelease(UUID releaseId) {
    Path path = resolveReleasePath(releaseId);
    if (!Files.isRegularFile(path)) {
      throw new OtaException(
          HttpStatus.NOT_FOUND, "RELEASE_FILE_NOT_FOUND", "Không tìm thấy tệp gói firmware.");
    }
    return path;
  }

  public void deleteReleaseQuietly(UUID releaseId) {
    deleteQuietly(resolveReleasePath(releaseId));
  }

  public void deleteQuietly(Path path) {
    if (path == null) {
      return;
    }
    try {
      Files.deleteIfExists(path);
    } catch (IOException ex) {
      LOG.warn("Không xóa được tệp firmware tạm {}: {}", path.getFileName(), ex.getMessage());
    }
  }

  private Path resolveReleasePath(UUID releaseId) {
    Path resolved = rootDir.resolve(releaseId + ".bin").normalize();
    if (!resolved.startsWith(rootDir)) {
      throw new IllegalStateException("Đường dẫn tệp firmware không hợp lệ");
    }
    return resolved;
  }

  private void ensureDirectories() {
    try {
      Files.createDirectories(rootDir);
      Files.createDirectories(tempDir);
    } catch (IOException ex) {
      throw new OtaException(
          HttpStatus.INTERNAL_SERVER_ERROR,
          "FIRMWARE_STORAGE_ERROR",
          "Thư mục lưu trữ firmware không khả dụng.");
    }
  }
}
