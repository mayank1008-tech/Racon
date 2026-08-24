package com.recon.ingest;

import com.recon.model.enums.FileFormat;
import com.recon.model.enums.SourceType;

/**
 * A registered input source (Step 1.1 Source Registration).
 * Immutable value describing one file the user hands to the pipeline.
 */
public class SourceDescriptor {

    private final String sourceName;
    private final SourceType sourceType;
    private final String filePath;
    private final FileFormat fileFormat;

    public SourceDescriptor(String sourceName,
                            SourceType sourceType,
                            String filePath,
                            FileFormat fileFormat) {
        this.sourceName = sourceName;
        this.sourceType = sourceType;
        this.filePath = filePath;
        this.fileFormat = fileFormat;
    }

    public String getSourceName() {
        return sourceName;
    }

    public SourceType getSourceType() {
        return sourceType;
    }

    public String getFilePath() {
        return filePath;
    }

    public FileFormat getFileFormat() {
        return fileFormat;
    }

    @Override
    public String toString() {
        return "SourceDescriptor{" +
                "sourceName='" + sourceName + '\'' +
                ", sourceType=" + sourceType +
                ", filePath='" + filePath + '\'' +
                ", fileFormat=" + fileFormat +
                '}';
    }
}
