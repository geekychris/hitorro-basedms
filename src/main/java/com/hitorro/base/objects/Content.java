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

import com.hitorro.base.typesystem.GuidBaseType;
import com.hitorro.base.typesystem.accessors.GuidAccessor;
import com.hitorro.basedms.cache.ContentTypeCache;
import com.hitorro.basedms.contentpropertyextractor.ContentExtractorContext;
import com.hitorro.basedms.exceptions.CategoryException;
import com.hitorro.basedms.session.DMSSession;
import com.hitorro.util.basefile.fs.BaseFile;
import com.hitorro.util.basefile.fs.file.FileFile;
import com.hitorro.util.core.Console;
import com.hitorro.util.core.Platform;
import com.hitorro.util.core.UTCDateUtil;
import com.hitorro.util.core.string.Fmt;
import com.hitorro.util.core.string.StringUtil;
import com.hitorro.util.core.valuemap.DomainValueIntf;
import com.hitorro.util.core.valuemap.ValueMap;
import com.hitorro.util.io.FileUtil;
import com.hitorro.util.io.IOUtil;
import com.hitorro.util.io.StoreException;
import com.hitorro.util.typesystem.BaseSession;
import com.hitorro.util.typesystem.HTObjectInputStream;
import com.hitorro.util.typesystem.HTObjectOutputStream;
import com.hitorro.util.typesystem.OnTrigger;

import jakarta.persistence.*;

import java.io.*;
import java.net.MalformedURLException;
import java.net.URL;
import java.sql.Blob;
import java.sql.SQLException;
import java.util.Date;
import java.util.HashSet;
import java.util.Set;

/**
 * A content object
 *
 * @author chris
 */
@Entity
@org.hibernate.annotations.Filter(name = com.hitorro.basedms.security.AccessFilter.Name, condition = com.hitorro.basedms.security.AccessFilter.ContentCondition, aliases = @org.hibernate.annotations.SqlFragmentAlias(alias = "alias", table = "Content"))
@Table(name = "Content", indexes = {
        // was @org.hibernate.annotations.Index on the field (removed in Hibernate 7)
        @jakarta.persistence.Index(name = "content_guid_idx", columnList = "guid")})
@com.hitorro.util.typesystem.annotation.TypeClassMetaInfo(shortTypeName = com.hitorro.util.typesystem.annotation.TypeClassMetaInfo.Content,
        onTriggers = {@com.hitorro.util.typesystem.annotation.ImplClassMeta(className = com.hitorro.basedms.BaseTypeOnTriggerGeneric.class, trigger = OnTrigger.TriggerType.OnNew),
                @com.hitorro.util.typesystem.annotation.ImplClassMeta(className = com.hitorro.basedms.BaseTypeOnTriggerGeneric.class, trigger = OnTrigger.TriggerType.BeforeSave),
                @com.hitorro.util.typesystem.annotation.ImplClassMeta(className = com.hitorro.basedms.BaseTypeOnTriggerGeneric.class, trigger = OnTrigger.TriggerType.BeforeDelete),
                @com.hitorro.util.typesystem.annotation.ImplClassMeta(className = com.hitorro.basedms.BaseTypeOnTriggerGeneric.class, trigger = OnTrigger.TriggerType.BeforePersist),
                @com.hitorro.util.typesystem.annotation.ImplClassMeta(className = com.hitorro.basedms.BaseTypeOnTriggerGeneric.class, trigger = OnTrigger.TriggerType.OnLoad)},
        isView = false,
        isPersisted = true,
        schemaVersion = Content.SerializationVersion,
		guidAccessor = GuidAccessor.class)
@com.hitorro.util.typesystem.annotation.UiTypeProperties(name = "Content",
        views = {@com.hitorro.util.typesystem.annotation.ViewClassReference(name = com.hitorro.util.typesystem.annotation.ViewClassReference.ListView, viewClass = Content.ContentListView.class),
                @com.hitorro.util.typesystem.annotation.ViewClassReference(name = com.hitorro.util.typesystem.annotation.ViewClassReference.EditView, viewClass = Content.ContentEditView.class),
                @com.hitorro.util.typesystem.annotation.ViewClassReference(name = com.hitorro.util.typesystem.annotation.ViewClassReference.InspectView, viewClass = Content.ContentInspectView.class)})
public class Content extends GuidBaseType implements com.hitorro.basedms.CategoryBaseInterface, com.hitorro.basedms.ContentProperties {
    public static final int SerializationVersion = 2;
    /** What {@link #getSerializationVersion()} reports to the base classes, which only know their own layout. */
    private static final int BaseLayoutVersion = 1;

    /** Status of a rendition that is queued or running, done, or given up on (until the next retry). */
    public static final String RenditionPending = "pending", RenditionReady = "ready", RenditionFailed = "failed";
    private static com.hitorro.basedms.NamedLong ContentIdNamedLong = com.hitorro.basedms.NamedLong.registerNamedLong("fscontentid", 1, 100, "unique content file name ids");
    
    @ElementCollection(fetch = FetchType.LAZY)
    @org.hibernate.annotations.Filter(name = com.hitorro.basedms.security.AccessFilter.Name, condition = com.hitorro.basedms.security.AccessFilter.ContentCategoryCondition, aliases = @org.hibernate.annotations.SqlFragmentAlias(alias = "alias", table = "content_category"))
    @CollectionTable(name = "content_category", joinColumns = @JoinColumn(name = "system_id"))
    @AttributeOverrides({
        @AttributeOverride(name = "m_domain", column = @Column(name = "domain")),
        @AttributeOverride(name = "m_value", column = @Column(name = "`value`"))
    })
    protected Set<com.hitorro.util.objects.EmbeddableDomainValue> categories = new HashSet<com.hitorro.util.objects.EmbeddableDomainValue>();
    
    @Column(name = "referenceCount")
    protected int referenceCount = 0;
    
    // transients.
    @Transient
    private transient BaseFile internalFile = null;
    
    @Transient
    private transient File linkFile = null;
    
    @Lob
    @Column(name = "blobContent", length = 1000000)
    private Blob blob;
    
    @Column(name = "StoreName", nullable = false)
    private String storeName;
    
    @Column(name = "originalFileName", length = 1024, nullable = false)
    private String originalFileName;
    
    // filename where it currently resides
    @Column(name = "fileName")
    private String fileName;
    
    @Column(name = "creationDate", nullable = false)
    @Temporal(TemporalType.DATE)
    private Date createDate = new Date();
    
    @Column(name = "contentTypeLiteral")
    private String contentTypeLiteral;

    /** The format of this content; {@code contentTypeLiteral} is kept in step for older readers. Null until set or resolved. */
    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "format_id")
    private Format format;

    /** Size or page selector of a rendition, e.g. {@code thumb_256} or {@code page_3}. */
    @Column(name = "pageModifier", length = 64)
    private String pageModifier;

    /** For a rendition: pending, ready or failed. Null for a content that is not a rendition. */
    @Column(name = "renditionStatus", length = 16)
    private String renditionStatus;

    @Column(name = "renditionError", length = 2000)
    private String renditionError;

    @Column(name = "renditionAttempts")
    private Integer renditionAttempts;

    /** The content a rendition was made from (an intermediate rendition for a multi-step path). */
    @Column(name = "sourceContentId")
    private Long sourceContentId;

    /** The RenditionDescriptor that asked for this rendition. */
    @Column(name = "renditionDescriptorId")
    private Long renditionDescriptorId;
    
    @OneToMany(mappedBy = "parentRendition", cascade = CascadeType.ALL, fetch = FetchType.LAZY)
    private Set<Content> renditions = new HashSet<Content>();
    
    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "contentrendition_id")
    private Content parentRendition;
    
    @Column(name = "resolutionAux")
    private String resolutionAux = new String();
    
    @Column(name = "width")
    private int width = 0;
    
    @Column(name = "height")
    private int height = 0;
    
    @Column(name = "bitRate")
    private int bitRate = 0;
    
    @Column(name = "durationSeconds")
    private int durationSeconds = 0;
    
    @Column(name = "codec")
    private String codec;
    
    @Column(name = "contentSize")
    private long contentSize = 0;

    @ManyToMany(mappedBy = "contents", fetch = FetchType.LAZY, cascade = {CascadeType.PERSIST, CascadeType.MERGE})
    @org.hibernate.annotations.Fetch(org.hibernate.annotations.FetchMode.SELECT)
    private Set<VersionableObject> versionableObjects = new HashSet<VersionableObject>();

    public Content() {
        if (BaseDMSService.s_initialized) {
            // only do basic initialization if we know that the dms service is initialized.
            init();
        }
    }

    /**
     * Attempt to populate the content object with any attributes we can figure out from the file.
     *
     * @return
     */
    public boolean fluff() {
        Set<Content> renditions = this.getRenditions();
        for (Content c : renditions) {
            c.fluff();
        }
        return ContentExtractorContext.getContext().fluff(this.getContentType().getMimeType(), this, getContentFile());
    }

    /**
     * Delete the content of this content file.  Only should be used if this content object has not yet been saved.
     */
    public boolean delete() throws IOException {
        Store s = getStore();
        if (s.getStoreTypeType() == StoreType.File) {
            return getStoreFile(s).delete();
        }
        return false;
    }

    public int getReferenceCount() {
        return referenceCount;
    }

    public void setReferenceCount(int val) {
        referenceCount = val;
    }


    public void incrementRefCount() {
        referenceCount++;
    }


    public void decrementRefCount() {
        referenceCount--;
    }

    public void delete(DMSSession session) {
        for (Content c : renditions) {
            c.delete(session);
        }
        super.delete(session);
    }

    private void init() {
        Store defaultStore = com.hitorro.basedms.StoreUtil.getDefaultStore();
        if (defaultStore != null) {
            this.setStoreName(defaultStore.getSoftGuid());
        }
    }

    public String getCodec() {
        return codec;
    }

    public void setCodec(String codec) {
        this.codec = codec;
    }

    public long getContentSize() {
        return contentSize;
    }

    public void setContentSize(long contentSize) {
        this.contentSize = contentSize;
    }

    public int getBitRate() {
        return bitRate;
    }

    public void setBitRate(int bitRate) {
        this.bitRate = bitRate;
    }

    public int getDurationSeconds() {
        return durationSeconds;
    }

    public void setDurationSeconds(int dur) {
        durationSeconds = dur;
    }

    @com.hitorro.util.typesystem.annotation.UiProperties(displayName = "Duration (mm:ss)", displayType = com.hitorro.util.typesystem.annotation.UiProperties.TextFieldDisplay, order = 50)
    public String getDurationMinutes() {
        return UTCDateUtil.secondsIntToString(getDurationSeconds(), false);
    }

    public int getWidth() {
        return width;
    }

    public void setWidth(int width) {
        this.width = width;
    }

    public int getHeight() {
        return height;
    }

    public void setHeight(int height) {
        this.height = height;
    }

    /**
     * Resolution of the content if that is known (such as 48kbs for cd quality audio, 320x240)
     *
     * @return
     */
    @com.hitorro.util.typesystem.annotation.UiProperties(displayName = "Resolution", displayType = com.hitorro.util.typesystem.annotation.UiProperties.TextFieldDisplay, order = 60)
    public String getResolutionAux() {
        return resolutionAux;
    }

    public void setResolutionAux(String resolution) {
        resolutionAux = resolution;
    }


    public boolean hasStringValue() {
        ContentType ct = getContentType();
        String mimet = ct.getMimeType();
        return mimet.indexOf("text") >= 0 || mimet.indexOf("html") >= 0;
    }

    public String getStringValue() {
        if (!hasStringValue()) {
            // this content doesn't content text
            return null;
        }
        try {
            InputStream is = getContent();
            if (is == null) {
                return null;
            }
            InputStreamReader reader = new InputStreamReader(is, StringUtil.UTF8Encoding);
            StringBuilder builder = new StringBuilder();
            int blen = 1024;
            char buffer[] = new char[blen];
            while (true) {
                int read = reader.read(buffer, 0, blen);
                if (read > 0) {
                    builder.append(buffer, 0, read);
                }
                if (read < blen) {
                    break;
                }
            }
            reader.close();

            return builder.toString();

        } catch (StoreException se) {
            com.hitorro.basedms.Log.basedms.error("Getting content ", se);
            return null;
        } catch (IOException ioe) {
            com.hitorro.basedms.Log.basedms.error("Getting content ", ioe);
            return null;
        }

    }

    ///////////////////////// OPEN LINKS /////////////////////////////////

    /**
     * Determines if this content object can be linked to the open world.
     *
     * @return
     */
    public boolean canBeLinked() {
        return getStore().getIsPubliclyVisible();
    }


    /**
     * Contains a link in the open link directory.
     *
     * @return
     */
    public boolean hasLink() {
        return getLinkFile().exists();
    }

    /**
     * Currently only works if the file is on a regular file system and not HDFS.
     *
     * @return
     * @throws IOException
     */
    public boolean createLink() throws IOException {
        File linkFile = getLinkFile();

        BaseFile sf = getStoreFile();
        if (!sf.isLocal()) {
            com.hitorro.basedms.Log.filesystem.error("Attempted to soft link non local file %s to %s", sf, linkFile);
            return false;
        }

        File sfFile = ((FileFile) sf).getJavaFile();
        if (!FileUtil.ensureParentDirectories(linkFile, true)) {
            return false;
        }
        return Platform.getPlatform().softLink(sfFile, getLinkFile());
    }

    public boolean removeLink() {
        File f = getLinkFile();
        if (f.exists()) {
            return f.delete();
        }
        return false;
    }


    public File getLinkFile() {
        if (linkFile == null) {
            linkFile = new File(getStore().getOpenResourceLocation(), fileName);
        }
        return linkFile;
    }


    public Set<Content> getRenditions() {
        return renditions;
    }

    public void setRenditions(Set<Content> renditions) {
        this.renditions = renditions;
    }


    @com.hitorro.util.typesystem.annotation.UiProperties(displayName = "Uploaded", displayType = com.hitorro.util.typesystem.annotation.UiProperties.TextFieldDisplay, order = 10)
    public Date getCreationDate() {
        return createDate;
    }

    protected void setCreationDate(Date date) {
        createDate = date;
    }

    public String getFileName() {
        return fileName;
    }

    public void setFileName(String m_fileName) {
        this.fileName = m_fileName;
    }

    /**
     * Get the file as an absolute url defined using docroot + filename we may not want to do this long term as this
     * exposes our content.
     *
     * @return
     */
    public String getExternalURL() {
        Store s = this.getStore();
        StoreType st = s.getStoreTypeType();
        if (st == null) {
            return null;
        }
        switch (st) {
            case Blob:
                return null;

            case File:
            case Unmanaged:
                String root = s.getDocRoot();
                String fn = this.getOriginalFileName();
                return Fmt.S("%s%s", root, fn);
            default:
                return this.getOriginalFileName();
        }
    }

    @com.hitorro.util.typesystem.annotation.UiProperties(displayName = "Original Name", displayType = com.hitorro.util.typesystem.annotation.UiProperties.TextFieldDisplay, order = 5)
    public String getOriginalFileName() {
        return originalFileName;
    }

    public void setOriginalFileName(String originalFileName) {
        this.originalFileName = StringUtil.truncateToLength(originalFileName, 1024);
    }

    @com.hitorro.util.typesystem.annotation.UiProperties(displayName = "Mime Type", displayType = com.hitorro.util.typesystem.annotation.UiProperties.TextFieldDisplay, order = 30)
    public ContentType getContentType() {
        ContentTypeCache cache = ContentTypeCache.getCache();
        return cache.getContentTypeByGuid(getContentTypeLiteral());
    }

    public void setContentType(ContentType ct) {
        if (ct == null) {
            Console.println("Null content in setContentType");
        }
        setContentTypeLiteral(ct.getSoftGuid());
    }

    String getContentTypeLiteral() {
        return contentTypeLiteral;
    }

    void setContentTypeLiteral(String s) {
        this.contentTypeLiteral = s;
    }

    public Format getFormat() {
        return format;
    }

    /** Sets the format and keeps the content type literal in step with its MIME type (backward compatibility). */
    public void setFormat(Format format) {
        this.format = format;
        if (format != null && format.getMimeType() != null) {
            ContentType ct = ContentTypeCache.getCache().getContentTypeByMimeType(format.getMimeType());
            if (ct != null) {
                setContentTypeLiteral(ct.getSoftGuid());
            }
        }
    }

    /** Sets the format without touching the content type literal (no content type cache needed). */
    void setFormatOnly(Format format) {
        this.format = format;
    }

    public String getPageModifier() {
        return pageModifier;
    }

    public void setPageModifier(String pageModifier) {
        this.pageModifier = pageModifier;
    }

    public String getRenditionStatus() {
        return renditionStatus;
    }

    public void setRenditionStatus(String renditionStatus) {
        this.renditionStatus = renditionStatus;
    }

    public String getRenditionError() {
        return renditionError;
    }

    public void setRenditionError(String renditionError) {
        this.renditionError = renditionError == null || renditionError.length() <= 2000 ? renditionError : renditionError.substring(0, 2000);
    }

    public int getRenditionAttempts() {
        return renditionAttempts == null ? 0 : renditionAttempts;
    }

    public void setRenditionAttempts(int attempts) {
        this.renditionAttempts = attempts;
    }

    public Long getSourceContentId() {
        return sourceContentId;
    }

    public void setSourceContentId(Long sourceContentId) {
        this.sourceContentId = sourceContentId;
    }

    public Long getRenditionDescriptorId() {
        return renditionDescriptorId;
    }

    public void setRenditionDescriptorId(Long renditionDescriptorId) {
        this.renditionDescriptorId = renditionDescriptorId;
    }

    public Blob getBlobContent() {
        return blob;
    }

    public void setBlobContent(Blob blob) {
        this.blob = blob;
    }

    public String getStoreName() {
        return storeName;
    }

    public void setStoreName(String store) {
        storeName = store;
    }

    public Store getStore() {
        return com.hitorro.basedms.StoreUtil.getStoreByGuid(storeName);
    }

    /**
     * Convenience method to set the store name
     *
     * @param store
     */
    public void setStore(Store store) {
        setStoreName(store.getName());
    }

    public boolean setContent(String originalFileName, BaseFile file, ContentType ct)
            throws StoreException, IOException {
        return setContent(originalFileName, file.getDataInputStream(), ct);
    }

    public boolean setContent(String originalFileName, File file, ContentType ct)
            throws StoreException, IOException {
        return setContent(originalFileName, FileUtil.getBufferedFileInputStream(file), ct);
    }

    public Content setContentRendition(BaseSession session,
                                       ContentType type,
                                       BaseFile file,
                                       String resolutionAux)
            throws IOException, StoreException {
        Content c = new Content();
        c.setResolutionAux(resolutionAux);
        c.setParentRendition(this);  // CRITICAL: Set bidirectional relationship
        this.getRenditions().add(c);
        c.setContent(file.getName(), file, type);
        session.persist(c);
        return c;
    }

    public Content setContentRendition(BaseSession session,
                                       ContentType type,
                                       File file,
                                       String resolutionAux)
            throws IOException, StoreException {
        Content c = new Content();
        c.setResolutionAux(resolutionAux);
        c.setParentRendition(this);  // CRITICAL: Set bidirectional relationship
        this.getRenditions().add(c);
        c.setContent(file.getName(), file, type);
        session.persist(c);
        return c;
    }


    public Content setContent(DMSSession session,
                              ContentType type,
                              InputStream is,
                              String resolution)
            throws IOException, StoreException {
        Content c = new Content();
        this.getRenditions().add(c);
        c.setContent(this.getOriginalFileName(), is, type);
        session.persist(c);
        return c;
    }

    /**
     * write content to a file
     *
     * @param f
     * @return
     * @throws StoreException
     * @throws IOException
     * @throws FileNotFoundException
     */
    public boolean getContent(File f)
            throws FileNotFoundException, IOException, StoreException {
        OutputStream os = FileUtil.getBufferedFileOutputStream(f, false);
        IOUtil.copyStream(getContent(), os);
        os.flush();
        os.close();
        return true;
    }

    public boolean getContent(BaseFile f)
            throws IOException, StoreException {
        OutputStream os = f.getDataOutputStream();
        IOUtil.copyStream(getContent(), os);
        os.flush();
        os.close();
        return true;
    }

    public BaseFile getContentFile() {
        Store store = this.getStore();
        StoreType st = store.getStoreTypeType();
        if (st.isFileStore() || st.isUnmanagedFileStore()) {
            return getStoreFile(store);
        } else {
            // cant get a file handle as its not on disk
            return null;
        }
    }

    /**
     * Get the size of the content.  If the flag is true, it will actually ask the backing storage for its size and not
     * rely upon the objects pre-computed value
     *
     * @param fromStore
     * @return
     */
    public long getContentSize(boolean fromStore) {
        if (fromStore) {
            Store s = this.getStore();
            StoreType st = s.getStoreTypeType();
            switch (st) {
                case Blob:

                    try {
                        return blob.length();
                    } catch (SQLException e) {
                    }
                    break;
                case File:

                    BaseFile f = getStoreFile(s);
                    if (f.exists()) {
                        return f.length();
                    }
                    break;
            }
        } else {
            return getContentSize();
        }
        return 0;
    }


    @com.hitorro.util.typesystem.annotation.UiProperties(displayName = "Size (kb)", displayType = com.hitorro.util.typesystem.annotation.UiProperties.TextFieldDisplay, order = 40)
    public long getContentSizeFromStoreKB() {
        long bytes = getContentSize(true);

        return bytes / 1024;
    }


    /**
     * Get a stream which represents the content the content object contains.
     *
     * @return
     * @throws StoreException
     * @throws FileNotFoundException
     */
    public InputStream getContent()
            throws StoreException, IOException {
        Store store = com.hitorro.basedms.StoreUtil.getStoreByGuid(storeName);
        if (store == null) {
            throw new StoreException("Store not defined for content");
        }

        if (store.getOffline() == true) {
            throw new StoreException(Fmt.S("Store %s offline", store.getName()));
        }

        StoreType st = store.getStoreTypeType();
        if (st == null) {
            com.hitorro.basedms.Log.basedms.error("Content object %s, does not have a store object", this.getId());
            return null;
        }
        // Dispatch to the backend registered for this StoreType.
        // Each concrete backend lives in its own class; adding a
        // sixth backend is "new class + registry entry" instead of
        // "modify this switch and the write switch below".
        return StoreBackendRegistry.forType(st).read(store, this);
    }


    private final BaseFile getStoreFile() {
        return getStoreFile(getStore());
    }

    private final BaseFile getStoreFile(Store s) {
        if (internalFile == null) {
            internalFile = s.getRootPathPath().getChild(this.getFileName());
        }
        return internalFile;
    }

    public boolean setContent(String originalFileName, InputStream is, ContentType ct)
            throws StoreException, IOException {
        Store store = setContentBasicParts(originalFileName, ct);
        // HITORRO-97: record the format at upload (MIME type, else extension) so the primary never lists a null one
        recordFormat();

        return setContentAux(store, originalFileName, is);
    }

    /** Sets the format from the content type's MIME type, else the file name's extension, when none is set; true if one is set after. */
    public boolean recordFormat() {
        if (this.format == null) {
            Format f = com.hitorro.basedms.rendition.FormatService.inferAsSystem(this);
            if (f != null) {
                setFormatOnly(f);
            }
        }
        return this.format != null;
    }

    private Store setContentBasicParts(String originalFileName, ContentType ct) throws StoreException {
        this.setOriginalFileName(originalFileName);
        this.setContentType(ct);
        Store store = getStore();
        if (store == null) {
            throw new StoreException("Store not defined for content");
        }
        if (store.getOffline() == true) {
            throw new StoreException(Fmt.S("Store %s offline", store.getName()));
        }
        return store;
    }

    private boolean setContentAux(Store store, String originalFileName, InputStream is)
            throws StoreException, IOException {
        StoreType st = store.getStoreTypeType();
        // Allocate a fresh id up front — id allocation is DMS
        // orchestration, not backend concern. Backends that don't
        // need it (Link, Blob) ignore the arg.
        long assignedId = 0L;
        try {
            assignedId = ContentIdNamedLong.getNextValue();
        } catch (Exception e) {
            com.hitorro.basedms.Log.basedms.error("%s %e", e, e);
        }
        return StoreBackendRegistry.forType(st)
                .write(store, this, originalFileName, is, assignedId);
    }

    /**
     * @param os
     */

    /**
     * private Blob m_blob;
     *
     * @param os
     */
    public void serialize(HTObjectOutputStream os)
            throws IOException, StoreException {
        os.writeInt(SerializationVersion);
        super.serialize(os);
        boolean writeContent = os.includeContent();

        os.writeString(storeName);
        os.writeString(originalFileName);
        os.writeString(fileName);
        os.writeDate(createDate);
        os.writeString(contentTypeLiteral);
        os.writeSetOfBaseType(renditions);
        os.writeVersionedObject(parentRendition);
        os.writeSetOfBaseType(versionableObjects);
        // Convert to interface type for serialization
        Set<DomainValueIntf> categoriesIntf = new HashSet<DomainValueIntf>(categories);
        os.writeSetOfDomainValue(categoriesIntf);
        os.writeInt(width);
        os.writeInt(height);
        os.writeInt(bitRate);
        os.writeInt(durationSeconds);
        os.writeString(codec);
        os.writeInt(referenceCount);

        // now lets write the content....or not
        if (writeContent) {
            Store s = this.getStore();
            StoreType st = s.getStoreTypeType();
            long length = getContentSize(true);
            os.writeLong(length);

            if (length > 0) {
                switch (st) {
                    case Blob:
                    case File:
                        InputStream is = getContent();


                        if (is != null) {
                            os.writeInputStream(is);
                        } else {
                            // XXX TODO remove
                            boolean foo = true;
                        }

                        break;
                }
            }
        } else {
            // we dont write out the content
            os.writeLong(0);
        }
        // version 2
        os.writeString(format == null ? null : format.getName());
        os.writeString(pageModifier);
        os.writeString(renditionStatus);
        os.writeString(renditionError);
        os.writeInt(renditionAttempts == null ? 0 : renditionAttempts);
        os.writeLong(sourceContentId == null ? 0L : sourceContentId);
    }

    public void deserialize(HTObjectInputStream is)
            throws IOException, ClassNotFoundException, StoreException {
        int version = is.readInt();
        super.deserialize(is);
        switch (version) {
            case 1:
            case 2:
                storeName = is.readString();
                originalFileName = is.readString();
                fileName = is.readString();
                createDate = is.readDate();
                contentTypeLiteral = is.readString();
                is.readSetOfHTSerializable(renditions);
                parentRendition = (Content) is.readVersionedObject();
                is.readSetOfHTSerializable(versionableObjects);
                // Read into temp set and convert to embeddable
                Set<DomainValueIntf> tempCategories = new HashSet<DomainValueIntf>();
                is.readSetOfDomainValue(tempCategories);
                setCategories(tempCategories);
                width = is.readInt();
                height = is.readInt();
                bitRate = is.readInt();
                durationSeconds = is.readInt();
                codec = is.readString();
                referenceCount = is.readInt();
                // now lets read the content .... or not
                long bytes = is.readLong();

                if (bytes > 0) {
                    if (is.ignoreInlineContent()) {
                        is.skipNBytes(bytes);
                    } else {
                        Store st = getStore();
                        if (st == null) {
                            Store defaultStore = com.hitorro.basedms.StoreUtil.getDefaultStore();
                            com.hitorro.basedms.Log.basedms.warn("Deserializer Unable to retrieve store %s, switching to %s",
                                    getStore(), defaultStore.getSoftGuid());
                            st = defaultStore;
                            setStore(st);
                        }
                        InputStream wrapper = is.getLimitedInputStream(bytes);
                        this.setContentAux(st, this.originalFileName, wrapper);
                    }
                }
                if (version >= 2) {
                    // the format itself is a row of its own: only its name travels, FormatService resolves it again
                    formatNameFromStream = is.readString();
                    pageModifier = is.readString();
                    renditionStatus = is.readString();
                    renditionError = is.readString();
                    int attempts = is.readInt();
                    renditionAttempts = attempts == 0 ? null : attempts;
                    long src = is.readLong();
                    sourceContentId = src == 0 ? null : src;
                }
        }


    }

    public int getSerializationVersion() {
        return BaseLayoutVersion;
    }

    /** Name of the format read from a version 2 stream, until a session resolves it; null otherwise. */
    @Transient
    private transient String formatNameFromStream;

    public String getFormatNameFromStream() {
        return formatNameFromStream;
    }

    // category stuff

    public Set<DomainValueIntf> getCategories() {
        // Return as interface type for compatibility
        return new HashSet<DomainValueIntf>(categories);
    }

    public void setCategories(Set<DomainValueIntf> cat) {
        // Convert from interface to embeddable implementation
        categories.clear();
        if (cat != null) {
            for (DomainValueIntf dv : cat) {
                if (dv instanceof com.hitorro.util.objects.EmbeddableDomainValue) {
                    categories.add((com.hitorro.util.objects.EmbeddableDomainValue) dv);
                } else {
                    categories.add(new com.hitorro.util.objects.EmbeddableDomainValue(dv.getDomain(), dv.getValue()));
                }
            }
        }
    }

    public void addCategory(String domain, String value) throws CategoryException {
        com.hitorro.basedms.CategoryBaseUtil.addCategory(domain, value, this);
    }

    public void processUnique(ValueMap<Category> cats, String domain, String value) {
        //do nothing.
    }

    /**
     * Evaluates if the domain value pair exists for this system object.
     *
     * @param domain
     * @param value
     * @return true if exists.
     */
    public boolean getCategoryValueExists(String domain, String value) {
        return com.hitorro.basedms.CategoryBaseUtil.getCategoryValueExists(domain, value, this);
    }

    public boolean getCategoryDomainExists(String domain) {
        return com.hitorro.basedms.CategoryBaseUtil.getCategoryDomainExists(domain, this);
    }

    /**
     * Remove a category if it exists.
     *
     * @param domain
     * @param value
     * @return true if a category was removed.
     */
    public boolean removeCategory(String domain, String value) {
        return com.hitorro.basedms.CategoryBaseUtil.removeCategory(domain, value, this);
    }

    public Set<VersionableObject> getVersionableObjects() {
        return versionableObjects;
    }

    public void setVersionableObjects(Set<VersionableObject> versionableObjects) {
        this.versionableObjects = versionableObjects;
    }

    public Content getParentRendition() {
        return parentRendition;
    }

    public void setParentRendition(Content parentRendition) {
        this.parentRendition = parentRendition;
    }


    /**
     * View class enumerating which fields to show when editing
     */
    @com.hitorro.util.typesystem.annotation.TypeClassMetaInfo(shortTypeName = "ContentListView",
            isView = true,
            isPersisted = false,
            schemaVersion = SerializationVersion)
    public abstract static class ContentListView {
        public abstract Date getCreationDate();


        public abstract String getOriginalFileName();


        public abstract String getContentSizeFromStoreKB();


        public abstract String getContentType();


        public abstract int getDurationMinutes();


        public abstract String getResolutionAux();
    }

    /**
     * View class enumerating which fields to show when editing
     */
    @com.hitorro.util.typesystem.annotation.TypeClassMetaInfo(shortTypeName = "ContentEditView",
            isView = true,
            isPersisted = false,
            schemaVersion = SerializationVersion)
    public abstract static class ContentEditView {
        public abstract Date getCreationDate();


        public abstract String getOriginalFileName();


        public abstract String getContentSizeFromStoreKB();


        public abstract String getContentType();


        public abstract int getDurationMinutes();


        public abstract String getResolutionAux();
    }

    /**
     * View class enumerating which fields to show when viewing
     */
    @com.hitorro.util.typesystem.annotation.TypeClassMetaInfo(shortTypeName = "ContentInspectView",
            isView = true,
            isPersisted = false,
            schemaVersion = SerializationVersion)
    public abstract static class ContentInspectView {
        public abstract Date getCreationDate();


        public abstract String getOriginalFileName();


        public abstract String getContentSizeFromStoreKB();


        public abstract String getContentType();


        public abstract int getDurationMinutes();


        public abstract String getResolutionAux();
    }
}
