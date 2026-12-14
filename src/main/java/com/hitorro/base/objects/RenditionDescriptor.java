package com.hitorro.base.objects;

import com.hitorro.util.typesystem.BaseType;
import com.hitorro.util.typesystem.annotation.TypeClassMetaInfo;
import jakarta.persistence.*;

/**
 * RenditionDescriptor - describes a rendition of content (images, videos, etc.)
 * 
 * A rendition is a transformed version of content, such as a thumbnail image,
 * a compressed video, or a format conversion.
 */
@Entity
@Table(name = "RenditionDescriptor")
@TypeClassMetaInfo(
    shortTypeName = "RD",  // Using "RD" as the short type name for RenditionDescriptor
    isView = false,
    isPersisted = true,
    schemaVersion = 1
)
public class RenditionDescriptor extends BaseType {
    public static final int SerializationVersion = 1;
    
    @Column(name = "name")

    private String name;
    
    @Column(name = "description")
    private String description;
    
    @Column(name = "width")
    private Integer width;
    
    @Column(name = "m_height")
    private Integer height;
    
    @Column(name = "m_format")
    private String format;
    
    /** The format of the rendition. New code states what it wants here (and in {@link #modifier}), not as width and height. */
    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "target_format_id")
    private Format targetFormat;

    /** Size or page selector, e.g. {@code thumb_256} or {@code page_3}; empty for the whole content at its natural size. */
    @Column(name = "modifier", length = 64)
    private String modifier;

    /** Transformer options as a flat JSON object (quality, dpi, ...); null for none. */
    @Column(name = "options", length = 1000)
    private String options;

    public RenditionDescriptor() {
        super();
    }

    /** A descriptor that asks for a format with a modifier. */
    public RenditionDescriptor(String name, Format targetFormat, String modifier) {
        this();
        this.name = name;
        setTargetFormat(targetFormat);
        this.modifier = modifier;
    }

    public Format getTargetFormat() {
        return targetFormat;
    }

    /** Also fills the legacy {@code format} string with the format's name, so older readers still see something. */
    public void setTargetFormat(Format targetFormat) {
        this.targetFormat = targetFormat;
        if (targetFormat != null) {
            this.format = targetFormat.getName();
        }
    }

    public String getModifier() {
        return modifier;
    }

    public void setModifier(String modifier) {
        this.modifier = modifier;
    }

    public String getOptions() {
        return options;
    }

    public void setOptions(String options) {
        this.options = options;
    }
    
    // Getters and Setters
    
    public String getName() {
        return name;
    }
    
    public void setName(String name) {
        this.name = name;
    }
    
    public String getDescription() {
        return description;
    }
    
    public void setDescription(String description) {
        this.description = description;
    }
    
    public Integer getWidth() {
        return width;
    }
    
    public void setWidth(Integer width) {
        this.width = width;
    }
    
    public Integer getHeight() {
        return height;
    }
    
    public void setHeight(Integer height) {
        this.height = height;
    }
    
    public String getFormat() {
        return format;
    }
    
    public void setFormat(String format) {
        this.format = format;
    }
    
    @Override
    public int getSerializationVersion() {
        return SerializationVersion;
    }
}
