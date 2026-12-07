package com.marketplace.backend.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/** UploadService.resolve: the same uploads folder whether the backend starts from the project root or from backend/. */
class UploadDirTest {

    @TempDir
    Path project;

    @Test
    void fromProjectRootUsesItsUploads() throws Exception {
        Files.createDirectories(project.resolve("uploads"));
        assertThat(UploadService.resolve("uploads", project)).isEqualTo(project.resolve("uploads"));
    }

    @Test
    void fromBackendFolderUsesTheProjectRootUploads() throws Exception {
        Path backend = Files.createDirectories(project.resolve("backend"));
        Files.createDirectories(project.resolve("uploads"));
        Files.createDirectories(backend.resolve("uploads"));   // an old copy there must not win
        assertThat(UploadService.resolve("uploads", backend)).isEqualTo(project.resolve("uploads"));
    }

    @Test
    void fromBackendFolderWithoutRootUploadsStaysLocal() throws Exception {
        Path backend = Files.createDirectories(project.resolve("backend"));
        assertThat(UploadService.resolve("uploads", backend)).isEqualTo(backend.resolve("uploads"));
    }

    @Test
    void absolutePathIsUsedAsIs() throws Exception {
        Path elsewhere = Files.createDirectories(project.resolve("srv/files"));
        assertThat(UploadService.resolve(elsewhere.toString(), project.resolve("backend"))).isEqualTo(elsewhere);
    }
}
