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

/**
 * HITORRO-106: a content file that a delete has made unreferenced and that is still to be removed from its store. It
 * is written in the same transaction as the delete (an outbox), so a crash after the commit loses nothing, and removed
 * once the file is gone or found to be referenced again. {@code attempts} and {@code lastError} record failed deletes.
 */
@Entity
// no index on (storeGuid, fileName): 1279 utf8mb4 characters exceed MySQL's 3072-byte key limit and halt the schema
// bootstrap; the queue is small and is only ever read whole, in id order
@Table(name = "pending_file_delete")
public class PendingFileDelete {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    private Long id;

    @Column(name = "storeGuid", length = 255, nullable = false)
    private String storeGuid;

    @Column(name = "fileName", length = 1024, nullable = false)
    private String fileName;

    @Column(name = "created_at", nullable = false)
    @Temporal(TemporalType.TIMESTAMP)
    private Date createdAt = new Date();

    @Column(name = "attempts", nullable = false)
    private int attempts = 0;

    @Column(name = "lastError", length = 2000)
    private String lastError;

    public PendingFileDelete() {
    }

    public PendingFileDelete(String storeGuid, String fileName) {
        this.storeGuid = storeGuid;
        this.fileName = fileName;
    }

    public Long getId() { return id; }
    public String getStoreGuid() { return storeGuid; }
    public String getFileName() { return fileName; }
    public Date getCreatedAt() { return createdAt; }
    public int getAttempts() { return attempts; }
    public String getLastError() { return lastError; }

    public void recordFailure(String error) {
        attempts++;
        lastError = error == null ? null : (error.length() > 2000 ? error.substring(0, 2000) : error);
    }
}
