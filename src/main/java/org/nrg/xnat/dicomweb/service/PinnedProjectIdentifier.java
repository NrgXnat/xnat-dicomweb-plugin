package org.nrg.xnat.dicomweb.service;

import org.dcm4che3.data.Attributes;
import org.nrg.xdat.om.XnatProjectdata;
import org.nrg.xnat.DicomObjectIdentifier;

import java.util.SortedSet;

/**
 * The site's DICOM object identifier with the project fixed to the one STOW-RS checked.
 * <p>
 * GradualDicomImporter decides the project itself, after any {@code AfterDicomRead} archive processors have run, and
 * falls back to the identifier whenever the requested project isn't in the user's project cache. Handing it this
 * identifier, and no project parameters, makes the importer store the instance in exactly the project whose edit
 * access was checked, or in the Unassigned prearchive when no project was resolved. Everything other than the project
 * (session and subject labels, tags, auto-archive) still comes from the site's identifier.
 */
public class PinnedProjectIdentifier implements DicomObjectIdentifier<XnatProjectdata> {
    private final DicomObjectIdentifier<XnatProjectdata> delegate;
    private final XnatProjectdata project;

    /**
     * @param delegate the site's identifier
     * @param project  the project to store into, or null for the Unassigned prearchive
     */
    public PinnedProjectIdentifier(final DicomObjectIdentifier<XnatProjectdata> delegate, final XnatProjectdata project) {
        this.delegate = delegate;
        this.project = project;
    }

    @Override
    public XnatProjectdata getProject(final Attributes o) {
        return project;
    }

    @Override
    public String getSessionLabel(final Attributes o) {
        return delegate.getSessionLabel(o);
    }

    @Override
    public String getSubjectLabel(final Attributes o) {
        return delegate.getSubjectLabel(o);
    }

    @Override
    public SortedSet<Integer> getTags() {
        return delegate.getTags();
    }

    @Override
    public Boolean requestsAutoarchive(final Attributes o) {
        return delegate.requestsAutoarchive(o);
    }

    @Override
    public boolean isCustomRoutingSupported() {
        return delegate.isCustomRoutingSupported();
    }
}
