/*
 * XNAT DICOMweb Plugin
 * Copyright (c) 2025 XNATWorks.
 * All rights reserved.
 */

package org.nrg.xnat.dicomweb.service.impl.strategy;

import org.dcm4che3.data.Attributes;
import org.dcm4che3.data.Tag;
import org.nrg.action.ClientException;
import org.nrg.action.ServerException;
import org.nrg.xdat.XDAT;
import org.nrg.xdat.om.XnatProjectdata;
import org.nrg.xft.security.UserI;
import org.nrg.xnat.DicomObjectIdentifier;
import org.nrg.xnat.archive.GradualDicomImporter;
import org.nrg.xnat.dicomweb.helpers.InputStreamFileWriterWrapper;
import org.nrg.xnat.dicomweb.parser.Mime4jHybridParser.MultipartPart;
import org.nrg.xnat.dicomweb.exceptions.ForbiddenException;
import org.nrg.xnat.dicomweb.service.FailedInstance;
import org.nrg.xnat.dicomweb.service.PinnedProjectIdentifier;
import org.nrg.xnat.dicomweb.service.StowProjectAccess;
import org.nrg.xnat.dicomweb.service.StowRsImportResult;
import org.nrg.xnat.dicomweb.service.SuccessfulInstance;
import org.nrg.xnat.dicomweb.util.DicomValidationUtils;
import org.nrg.xnat.dicomweb.util.DicomWebUtils;
import org.nrg.xnat.restlet.util.FileWriterWrapperI;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import javax.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.net.MalformedURLException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * DICOM import strategy using XNAT's GradualDicomImporter.
 * This is XNAT's standard import pipeline which handles:
 * - DICOM parsing and metadata extraction
 * - Session creation in prearchive
 * - File storage with proper directory structure
 */
@Component
public class GradualDicomImporterStrategy implements DicomImportStrategy {

    private static final Logger logger = LoggerFactory.getLogger(GradualDicomImporterStrategy.class);

    private final StowProjectAccess projectAccess;

    @Autowired
    public GradualDicomImporterStrategy(final StowProjectAccess projectAccess) {
        this.projectAccess = projectAccess;
    }

    @Override
    public String getName() {
        return "GradualDicomImporter";
    }

    /**
     * Import DICOM instances and return complete results.
     *
     * <p>This implementation:
     * <ol>
     *   <li>Imports to prearchive using GradualDicomImporter</li>
     *   <li>Returns prearchive URIs (build/archive handled by service layer)</li>
     * </ol>
     *
     * <p><b>Note</b>: Concurrent upload handling and session building is currently
     * managed by StowRsServiceImpl. Future refactoring will move this logic into
     * the strategy itself.
     *
     * @param user The authenticated user
     * @param parts The parsed multipart parts
     * @param params Import parameters
     * @param request HTTP request (currently unused, for future DICOMweb URL building)
     * @return Import result with prearchive URIs and instance status
     */
    @Override
    public StowRsImportResult importInstances(UserI user,
                                             List<MultipartPart> parts,
                                             Map<String, Object> params,
                                             HttpServletRequest request) {
        Set<String> prearchiveUris = new HashSet<>();
        List<SuccessfulInstance> successfulInstances = new ArrayList<>();
        List<FailedInstance> failedInstances = new ArrayList<>();

        // Call legacy method to do actual import
        importInstances(user, parts, params, prearchiveUris, successfulInstances, failedInstances);

        // Return prearchive URIs as "archive URLs" for now
        // (StowRsServiceImpl will handle build/archive)
        return new StowRsImportResult(prearchiveUris, successfulInstances, failedInstances);
    }

    @Override
    @SuppressWarnings("unchecked") // resolveTargetProjectId has checked the identifier's type
    public void importInstances(UserI user, List<MultipartPart> parts,
                                 Map<String, Object> params,
                                 Set<String> prearchiveUris,
                                 List<SuccessfulInstance> successfulInstances,
                                 List<FailedInstance> failedInstances) {
        logger.info("Importing {} parts to prearchive via GradualDicomImporter", parts.size());

        for (int i = 0; i < parts.size(); i++) {
            MultipartPart part = parts.get(i);

            // Pre-validation: Check if this looks like a DICOM file
            FailedInstance validationFailure = DicomValidationUtils.validateDicomPart(part, i);
            if (validationFailure != null) {
                logger.warn("Part {} failed pre-validation: {}", i, validationFailure.getErrorMessage());
                failedInstances.add(validationFailure);
                continue;
            }

            try {
                // Extract SOP UIDs from DICOM before importing
                DicomInstanceInfo instanceInfo = extractDicomInfo(part, i);

                // Work out which project XNAT will store this instance in, and refuse it unless the user may
                // store there. Site-wide requests have no project in the URL, and a request parameter or the
                // DICOM headers can name any project.
                final Object identifier = getDicomObjectIdentifier();
                final XnatProjectdata target;
                try {
                    final String projectId = resolveTargetProjectId(user, params, instanceInfo.attributes, identifier);
                    if (projectId == null) {
                        target = null;
                    } else {
                        try {
                            target = projectAccess.requireStorableProject(user, projectId);
                        } catch (ForbiddenException e) {
                            logger.warn("User {} may not store into project {}; refusing instance {}",
                                    user.getUsername(), projectId, i);
                            failedInstances.add(FailedInstance.notAuthorized(i, instanceInfo.sopClassUid,
                                    instanceInfo.sopInstanceUid));
                            continue;
                        }
                    }
                } catch (ClientException | ServerException | RuntimeException e) {
                    // Fail this instance only, as the importer itself does when it can't work out the project
                    logger.error("Cannot determine the target project for instance {}: {}", i, e.getMessage(), e);
                    failedInstances.add(FailedInstance.processingFailure(i,
                            "Cannot determine the target project: " + e.getMessage()));
                    continue;
                }
                // Pin the checked project: the importer gets no project parameters and an identifier that returns
                // exactly this project (or none, for Unassigned), so neither its archive processors nor its
                // project cache can send the instance anywhere else.
                final Map<String, Object> importParams = StowProjectAccess.withoutProjectParams(params);
                final Object pinnedIdentifier = new PinnedProjectIdentifier(
                        (DicomObjectIdentifier<XnatProjectdata>) identifier, target);

                List<String> importedUris = importInstance(user, part, i, importParams, pinnedIdentifier);
                if (importedUris != null && !importedUris.isEmpty()) {
                    prearchiveUris.addAll(importedUris);
                    // Add to successful instances with extracted UIDs
                    successfulInstances.add(new SuccessfulInstance(
                            instanceInfo.sopClassUid,
                            instanceInfo.sopInstanceUid,
                            instanceInfo.studyInstanceUid,
                            instanceInfo.seriesInstanceUid,
                            importedUris.get(0)
                    ));
                }
            } catch (ClientException | ServerException e) {
                logger.error("Failed to import instance {}: {}", i, e.getMessage(), e);
                FailedInstance failure = FailedInstance.processingFailure(i, e.getMessage());
                failedInstances.add(failure);
            } catch (IOException e) {
                logger.error("Failed to parse DICOM instance {}: {}", i, e.getMessage(), e);
                FailedInstance failure = FailedInstance.processingFailure(i, "Failed to parse DICOM: " + e.getMessage());
                failedInstances.add(failure);
            }
        }

        logger.info("GradualDicomImporter completed: {} sessions, {} failures",
            prearchiveUris.size(), failedInstances.size());
    }

    /**
     * Import a single DICOM instance using GradualDicomImporter.
     */
    List<String> importInstance(UserI user, MultipartPart part, int index,
                                         Map<String, Object> params, Object identifier)
            throws ServerException, ClientException {

        FileWriterWrapperI fw = new InputStreamFileWriterWrapper(part, index);
        logger.debug("Importing DICOM instance: {} ({} bytes)", fw.getName(), part.getSize());

        final GradualDicomImporter importer = new GradualDicomImporter(
            getClass().getName(),
            user,
            fw,
            params
        );

        // Set the DICOM object identifier
        setDicomObjectIdentifier(importer, identifier);

        // Import and return URIs
        try {
            List<String> importedUris = importer.call();
            if (importedUris != null) {
                logger.debug("Successfully imported to: {}", importedUris);
                return importedUris;
            } else {
                logger.warn("Import returned null URIs");
                return null;
            }
        } catch (Exception e) {
            logger.error("Failed to import DICOM instance: {}", e.getMessage());
            throw new ServerException("DICOM import failed: " + e.getMessage(), e);
        }
    }

    /**
     * Extract DICOM instance information (SOP UIDs) from multipart part.
     */
    private DicomInstanceInfo extractDicomInfo(MultipartPart part, int index) throws IOException {
        Attributes attrs;
        try {
            attrs = DicomWebUtils.readDicom(part.getInputStream(), false);  // Don't include pixel data
        } catch (Exception e) {
            logger.error("Failed to parse DICOM at index {}", index, e);
            throw new IOException("Failed to parse DICOM: " + e.getMessage(), e);
        }

        String sopInstanceUid = attrs.getString(Tag.SOPInstanceUID);
        String sopClassUid = attrs.getString(Tag.SOPClassUID);
        String studyInstanceUid = attrs.getString(Tag.StudyInstanceUID);
        String seriesInstanceUid = attrs.getString(Tag.SeriesInstanceUID);

        if (sopInstanceUid == null) {
            throw new IOException("Missing SOPInstanceUID in DICOM file");
        }
        if (sopClassUid == null) {
            throw new IOException("Missing SOPClassUID in DICOM file");
        }

        logger.debug("Extracted DICOM info: SOP Instance UID={}, SOP Class UID={}, Study UID={}, Series UID={}",
                    sopInstanceUid, sopClassUid, studyInstanceUid, seriesInstanceUid);

        return new DicomInstanceInfo(sopInstanceUid, sopClassUid, studyInstanceUid, seriesInstanceUid, attrs);
    }

    /**
     * Gets the site's DICOM object identifier, which the importer uses to route instances to projects.
     */
    Object getDicomObjectIdentifier() throws ServerException {
        try {
            return XDAT.getContextService().getBean("dicomObjectIdentifier");
        } catch (Exception e) {
            logger.error("Failed to get the DicomObjectIdentifier bean", e);
            throw new ServerException("DICOM import configuration error: " + e.getMessage(), e);
        }
    }

    /**
     * Resolves the project the importer will store an instance in. See
     * {@link StowProjectAccess#resolveTargetProjectId(UserI, Map, Attributes, DicomObjectIdentifier)}.
     */
    @SuppressWarnings("unchecked")
    private String resolveTargetProjectId(UserI user, Map<String, Object> params, Attributes attributes,
                                          Object identifier) throws ClientException, ServerException {
        if (!(identifier instanceof DicomObjectIdentifier)) {
            // Without the identifier the target project can't be known, so don't import
            throw new ServerException("Cannot determine the target project: the dicomObjectIdentifier bean is a "
                    + (identifier == null ? "null" : identifier.getClass().getName()));
        }
        try {
            return projectAccess.resolveTargetProjectId(user, params, attributes,
                    (DicomObjectIdentifier<XnatProjectdata>) identifier);
        } catch (MalformedURLException e) {
            throw new ClientException("Invalid dest parameter: " + e.getMessage(), e);
        }
    }

    /**
     * Set DICOM object identifier using reflection.
     */
    private void setDicomObjectIdentifier(GradualDicomImporter importer, Object identifier) throws ServerException {
        try {
            java.lang.reflect.Method setIdentifierMethod = null;
            for (java.lang.reflect.Method method : importer.getClass().getMethods()) {
                if ("setIdentifier".equals(method.getName()) && method.getParameterCount() == 1) {
                    setIdentifierMethod = method;
                    break;
                }
            }
            if (setIdentifierMethod != null) {
                setIdentifierMethod.invoke(importer, identifier);
            } else {
                logger.warn("Could not find setIdentifier method on GradualDicomImporter");
            }
        } catch (Exception e) {
            logger.error("Failed to set DicomObjectIdentifier bean", e);
            throw new ServerException("DICOM import configuration error: " + e.getMessage(), e);
        }
    }

    /**
     * Simple holder for DICOM instance information.
     */
    private static class DicomInstanceInfo {
        final String sopInstanceUid;
        final String sopClassUid;
        final String studyInstanceUid;
        final String seriesInstanceUid;
        final Attributes attributes;

        DicomInstanceInfo(String sopInstanceUid, String sopClassUid,
                         String studyInstanceUid, String seriesInstanceUid, Attributes attributes) {
            this.sopInstanceUid = sopInstanceUid;
            this.sopClassUid = sopClassUid;
            this.studyInstanceUid = studyInstanceUid;
            this.seriesInstanceUid = seriesInstanceUid;
            this.attributes = attributes;
        }
    }
}
