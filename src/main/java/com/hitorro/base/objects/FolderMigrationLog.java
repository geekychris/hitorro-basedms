/*
 * Copyright (c) 2006-2025 Chris Collins
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in all
 * copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
 * SOFTWARE.
 */
package com.hitorro.base.objects;

import jakarta.persistence.*;

import java.util.Date;

/** One decision the folder migration took, so an operator can see what moved where (table {@code folder_migration_log}). */
@Entity
@Table(name = "folder_migration_log", indexes = {@Index(name = "folder_migration_log_folder_idx", columnList = "folder_id")})
public class FolderMigrationLog {
    public static final String Cabinet = "cabinet", Nested = "nested", Legacy = "legacy", Renamed = "renamed", Cycle = "cycle",
            TooLong = "path-too-long", Widened = "widen-name", Index = "index";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    private Long id;

    @Column(name = "run_time", nullable = false)
    @Temporal(TemporalType.TIMESTAMP)
    private Date time = new Date();

    @Column(name = "folder_id")
    private Long folderId;

    @Column(name = "folder_name", length = 255)
    private String folderName;

    @Column(name = "action", length = 40, nullable = false)
    private String action;

    @Column(name = "detail", length = 1000)
    private String detail;

    public FolderMigrationLog() {
    }

    public Long getId() {
        return id;
    }

    public Date getTime() {
        return time;
    }

    public Long getFolderId() {
        return folderId;
    }

    public String getFolderName() {
        return folderName;
    }

    public String getAction() {
        return action;
    }

    public String getDetail() {
        return detail;
    }
}
