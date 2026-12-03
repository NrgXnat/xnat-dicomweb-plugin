package org.nrg.xnat.dicomweb.service;

import org.dcm4che3.data.Attributes;
import org.nrg.xdat.om.XnatProjectdata;
import org.nrg.xft.security.UserI;
import org.nrg.xnat.DicomObjectIdentifier;
import org.nrg.xnat.dicomweb.exceptions.BadRequestException;
import org.nrg.xnat.dicomweb.exceptions.ForbiddenException;
import org.nrg.xnat.helpers.prearchive.PrearcUtils;
import org.nrg.xnat.helpers.uri.URIManager;
import org.nrg.xnat.restlet.util.RequestUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.net.MalformedURLException;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Decides which project a STOW-RS instance is stored in, and whether the requesting user may store there.
 *
 * <p>Storing requires the access XNAT requires to archive or move sessions in a project's prearchive
 * ({@link PrearcUtils#canModify(UserI, String)}): site admin, or edit access to the project's session data,
 * which owners and members have. Read access, which collaborators and every user of a public project have,
 * is not enough.
 */
@Component
public class StowProjectAccess {

    private static final Logger logger = LoggerFactory.getLogger(StowProjectAccess.class);

    /** The request parameters that name a project for XNAT's importers. */
    private static final List<String> PROJECT_PARAMS = Arrays.asList(URIManager.PROJECT_ID, RequestUtil.DEST);

    /**
     * Returns the project named in a project-scoped STOW-RS request if the user may store into it.
     *
     * @throws ForbiddenException if the project doesn't exist, the user can't read it, or the user can read it
     *                            but not store into it
     */
    public XnatProjectdata requireStorableProject(final UserI user, final String projectId) {
        final XnatProjectdata project = findReadableProject(projectId, user);
        if (project == null) {
            logger.error("Project '{}' not found or user '{}' does not have access", projectId, user.getUsername());
            throw new ForbiddenException("Project", projectId);
        }
        if (!canStore(user, project.getId())) {
            logger.warn("User '{}' can read project '{}' but may not store into it", user.getUsername(), project.getId());
            throw new ForbiddenException("Project", projectId);
        }
        return project;
    }

    /**
     * Rejects a project-scoped STOW-RS request whose query parameters name a different project than its URL.
     * {@code PROJECT_ID} and {@code dest} used to override the URL's project; they no longer do, and a request that
     * relies on that gets a 400 rather than having its data stored somewhere it didn't ask for. Each parameter is
     * checked on its own, so a {@code dest} naming another project is rejected even next to a matching
     * {@code PROJECT_ID}. A parameter naming the URL's project, by ID or alias, is accepted. The message is the same
     * whether or not the named project exists or is visible to the user.
     *
     * @param project the project in the URL, as returned by {@link #requireStorableProject(UserI, String)}
     *
     * @throws BadRequestException if a parameter names another project, or {@code dest} can't be parsed
     */
    public void rejectConflictingProject(final UserI user, final XnatProjectdata project, final Map<String, ?> params) {
        if (params == null || params.isEmpty()) {
            return;
        }
        // XNAT reads dest only when PROJECT_ID is absent, so checking only the project it would use would let a
        // conflicting dest through next to a matching PROJECT_ID.
        for (final String name : PROJECT_PARAMS) {
            if (!params.containsKey(name)) {
                continue;
            }
            final String requested;
            try {
                requested = requestedProject(Collections.<String, Object>singletonMap(name, params.get(name)));
            } catch (MalformedURLException | RuntimeException e) {
                throw new BadRequestException(name, "can't be parsed");
            }
            if (requested == null || namesProject(user, project, requested)) {
                continue;
            }
            logger.warn("User '{}' sent project-scoped STOW-RS for '{}' with {} naming project '{}'; rejecting",
                    user.getUsername(), project.getId(), name, requested);
            throw new BadRequestException("The PROJECT_ID or dest parameter names a different project than the URL ('"
                    + project.getId() + "'). Data is stored in the project in the URL; remove the parameter, or use "
                    + "that project's URL.");
        }
    }

    private boolean namesProject(final UserI user, final XnatProjectdata project, final String idOrAlias) {
        if (idOrAlias.equals(project.getId())) {
            return true;
        }
        final XnatProjectdata named = findReadableProject(idOrAlias, user);
        return named != null && project.getId().equals(named.getId());
    }

    /**
     * Whether the user may store DICOM instances into the project. Returns false when that can't be determined.
     */
    public boolean canStore(final UserI user, final String projectId) {
        if (user == null || projectId == null) {
            return false;
        }
        try {
            return hasEditAccess(user, projectId);
        } catch (Exception e) {
            logger.warn("Unable to determine whether user '{}' may store into project '{}'; refusing",
                    user.getUsername(), projectId, e);
            return false;
        }
    }

    /**
     * Resolves the project XNAT's GradualDicomImporter will store an instance in, the way the importer does it:
     * the project ID or alias in the request parameters ({@code PROJECT_ID}, or the project in {@code dest}) if the
     * user can see that project, otherwise the project the DICOM object identifier derives from the instance.
     *
     * @return the project ID, or null when neither names a project, in which case the instance goes to the
     *         Unassigned prearchive
     *
     * @throws MalformedURLException if the {@code dest} parameter can't be parsed
     */
    public String resolveTargetProjectId(final UserI user,
                                         final Map<String, Object> params,
                                         final Attributes attributes,
                                         final DicomObjectIdentifier<XnatProjectdata> identifier)
            throws MalformedURLException {
        final String requested = PrearcUtils.identifyProject(params);
        if (requested != null) {
            final XnatProjectdata project = findReadableProject(requested, user);
            if (project != null) {
                return project.getId();
            }
            logger.debug("Requested project '{}' not found or not readable by '{}'; using the DICOM object identifier",
                    requested, user.getUsername());
        }
        try {
            final XnatProjectdata identified = identifier.getProject(attributes);
            return identified == null ? null : identified.getId();
        } catch (Throwable t) {
            // The importer treats an identifier failure as "no project" too, and stores the instance in Unassigned
            logger.error("Error identifying the project from the DICOM attributes", t);
            return null;
        }
    }

    /**
     * Returns a copy of the parameters without the ones that name a project ({@code PROJECT_ID} and {@code dest}),
     * so GradualDicomImporter takes the project from a {@link PinnedProjectIdentifier} instead of resolving it again.
     * A named project is not binding on the importer: it falls back to the identifier when the project isn't in the
     * user's project cache.
     */
    public static Map<String, Object> withoutProjectParams(final Map<String, Object> params) {
        final Map<String, Object> stripped = new HashMap<>(params);
        PROJECT_PARAMS.forEach(stripped::remove);
        return stripped;
    }

    /**
     * The project named by {@code PROJECT_ID}, or by the project in {@code dest}, the way XNAT's importer reads them.
     */
    protected String requestedProject(final Map<String, Object> params) throws MalformedURLException {
        return PrearcUtils.identifyProject(params);
    }

    protected boolean hasEditAccess(final UserI user, final String projectId) throws Exception {
        return PrearcUtils.canModify(user, projectId);
    }

    protected XnatProjectdata findReadableProject(final String idOrAlias, final UserI user) {
        return XnatProjectdata.getProjectByIDorAlias(idOrAlias, user, false);
    }
}
