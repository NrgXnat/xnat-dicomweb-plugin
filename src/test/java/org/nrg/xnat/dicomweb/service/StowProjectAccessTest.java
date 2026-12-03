package org.nrg.xnat.dicomweb.service;

import org.dcm4che3.data.Attributes;
import org.junit.Before;
import org.junit.Test;
import org.nrg.xdat.om.XnatProjectdata;
import org.nrg.xft.security.UserI;
import org.nrg.xnat.DicomObjectIdentifier;
import org.nrg.xnat.dicomweb.exceptions.BadRequestException;
import org.nrg.xnat.dicomweb.exceptions.ForbiddenException;
import org.nrg.xnat.helpers.uri.URIManager;
import org.nrg.xnat.restlet.util.RequestUtil;

import java.net.MalformedURLException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public class StowProjectAccessTest {

    private static final String READ_ONLY = "READ_ONLY";
    private static final String WRITABLE  = "WRITABLE";
    private static final String BROKEN    = "BROKEN";
    private static final String WRITABLE_ALIAS = "WRITABLE_ALIAS";

    private final Map<String, XnatProjectdata> readable = new HashMap<>();
    private final Set<String>                  editable = new HashSet<>();

    private UserI                                    user;
    private DicomObjectIdentifier<XnatProjectdata>   identifier;
    private StowProjectAccess                        access;

    @Before
    @SuppressWarnings("unchecked")
    public void setUp() {
        user = mock(UserI.class);
        when(user.getUsername()).thenReturn("someone");
        identifier = mock(DicomObjectIdentifier.class);

        readable.put(READ_ONLY, project(READ_ONLY));
        readable.put(WRITABLE, project(WRITABLE));
        readable.put(BROKEN, project(BROKEN));
        readable.put(WRITABLE_ALIAS, readable.get(WRITABLE));
        editable.add(WRITABLE);

        access = new StowProjectAccess() {
            @Override
            protected boolean hasEditAccess(final UserI user, final String projectId) {
                if (BROKEN.equals(projectId)) {
                    throw new IllegalStateException("permissions lookup failed");
                }
                return editable.contains(projectId);
            }

            @Override
            protected XnatProjectdata findReadableProject(final String idOrAlias, final UserI user) {
                return readable.get(idOrAlias);
            }

            @Override
            protected String requestedProject(final Map<String, Object> params) throws MalformedURLException {
                // XNAT's URI parser needs a running XNAT; stand in for its dest parsing
                final Object dest = params.get(RequestUtil.DEST);
                if (!params.containsKey(URIManager.PROJECT_ID) && dest != null) {
                    if (!dest.toString().startsWith("/prearchive/projects/")) {
                        throw new MalformedURLException("bad dest " + dest);
                    }
                    return dest.toString().substring("/prearchive/projects/".length());
                }
                return super.requestedProject(params);
            }
        };
    }

    @Test
    public void canStoreOnlyWithEditAccess() {
        assertTrue(access.canStore(user, WRITABLE));
        assertFalse(access.canStore(user, READ_ONLY));
    }

    @Test
    public void canStoreRefusesWhenAccessCantBeDetermined() {
        assertFalse(access.canStore(user, BROKEN));
        assertFalse(access.canStore(null, WRITABLE));
        assertFalse(access.canStore(user, null));
    }

    @Test
    public void requireStorableProjectReturnsWritableProject() {
        assertSame(readable.get(WRITABLE), access.requireStorableProject(user, WRITABLE));
    }

    @Test(expected = ForbiddenException.class)
    public void requireStorableProjectRefusesReadOnlyProject() {
        access.requireStorableProject(user, READ_ONLY);
    }

    @Test(expected = ForbiddenException.class)
    public void requireStorableProjectRefusesUnreadableProject() {
        access.requireStorableProject(user, "NO_ACCESS");
    }

    @Test
    public void resolveUsesRequestedProjectTheUserCanSee() throws Exception {
        assertEquals(READ_ONLY, access.resolveTargetProjectId(user, params(READ_ONLY), new Attributes(), identifier));
        verify(identifier, never()).getProject(any());
    }

    @Test
    public void resolveFallsBackToIdentifierWhenRequestedProjectIsNotVisible() throws Exception {
        final Attributes attributes = new Attributes();
        when(identifier.getProject(attributes)).thenReturn(readable.get(WRITABLE));
        assertEquals(WRITABLE, access.resolveTargetProjectId(user, params("NO_ACCESS"), attributes, identifier));
    }

    @Test
    public void resolveUsesIdentifierWhenNoProjectIsRequested() throws Exception {
        final Attributes attributes = new Attributes();
        final XnatProjectdata other = project("NOT_READABLE_BY_USER");
        when(identifier.getProject(attributes)).thenReturn(other);
        assertEquals("NOT_READABLE_BY_USER", access.resolveTargetProjectId(user, new HashMap<>(), attributes, identifier));
    }

    @Test
    public void resolveReturnsNullForUnassigned() throws Exception {
        when(identifier.getProject(any())).thenReturn(null);
        assertNull(access.resolveTargetProjectId(user, new HashMap<>(), new Attributes(), identifier));
    }

    @Test
    public void resolveTreatsIdentifierFailureAsUnassigned() throws Exception {
        when(identifier.getProject(any())).thenThrow(new RuntimeException("identifier failed"));
        assertNull(access.resolveTargetProjectId(user, new HashMap<>(), new Attributes(), identifier));
    }

    @Test
    public void withoutProjectParamsDropsProjectAndDestOnACopy() {
        final Map<String, Object> original = params("SOMETHING_ELSE");
        original.put(RequestUtil.DEST, "/prearchive/projects/OTHER");
        original.put("strategy", "GradualDicomImporter");

        final Map<String, Object> stripped = StowProjectAccess.withoutProjectParams(original);

        assertFalse(stripped.containsKey(URIManager.PROJECT_ID));
        assertFalse(stripped.containsKey(RequestUtil.DEST));
        assertEquals("GradualDicomImporter", stripped.get("strategy"));
        assertEquals("SOMETHING_ELSE", original.get(URIManager.PROJECT_ID));
        assertEquals("/prearchive/projects/OTHER", original.get(RequestUtil.DEST));
    }

    private static Map<String, Object> params(final String projectId) {
        final Map<String, Object> params = new HashMap<>();
        params.put(URIManager.PROJECT_ID, projectId);
        return params;
    }

    private static XnatProjectdata project(final String id) {
        final XnatProjectdata project = mock(XnatProjectdata.class);
        when(project.getId()).thenReturn(id);
        return project;
    }

    @Test
    public void acceptsParametersNamingTheUrlProjectByIdOrAlias() {
        final XnatProjectdata project = readable.get(WRITABLE);
        access.rejectConflictingProject(user, project, new HashMap<String, String>());
        access.rejectConflictingProject(user, project, singleParam(URIManager.PROJECT_ID, WRITABLE));
        access.rejectConflictingProject(user, project, singleParam(URIManager.PROJECT_ID, WRITABLE_ALIAS));
        access.rejectConflictingProject(user, project, singleParam(RequestUtil.DEST, "/prearchive/projects/" + WRITABLE));
        access.rejectConflictingProject(user, project, singleParam("strategy", "GradualDicomImporter"));
    }

    @Test
    public void rejectsParametersNamingAnotherProject() {
        final XnatProjectdata project = readable.get(WRITABLE);
        assertBadRequest(project, singleParam(URIManager.PROJECT_ID, READ_ONLY));
        assertBadRequest(project, singleParam(URIManager.PROJECT_ID, "NO_SUCH_PROJECT"));
        assertBadRequest(project, singleParam(RequestUtil.DEST, "/prearchive/projects/" + READ_ONLY));
    }

    @Test
    public void rejectsADestThatCantBeParsed() {
        assertBadRequest(readable.get(WRITABLE), singleParam(RequestUtil.DEST, "not a uri"));
    }

    /**
     * XNAT reads dest only when PROJECT_ID is absent, so each parameter is checked on its own.
     */
    @Test
    public void rejectsADestNamingAnotherProjectNextToAMatchingProjectId() {
        final Map<String, String> params = singleParam(URIManager.PROJECT_ID, WRITABLE);
        params.put(RequestUtil.DEST, "/prearchive/projects/" + READ_ONLY);
        assertBadRequest(readable.get(WRITABLE), params);
    }

    @Test
    public void rejectsADestThatCantBeParsedNextToAMatchingProjectId() {
        final Map<String, String> params = singleParam(URIManager.PROJECT_ID, WRITABLE);
        params.put(RequestUtil.DEST, "not a uri");
        assertBadRequest(readable.get(WRITABLE), params);
    }

    @Test
    public void acceptsAProjectIdAndADestThatBothNameTheUrlProject() {
        final Map<String, String> params = singleParam(URIManager.PROJECT_ID, WRITABLE_ALIAS);
        params.put(RequestUtil.DEST, "/prearchive/projects/" + WRITABLE);
        access.rejectConflictingProject(user, readable.get(WRITABLE), params);
    }

    private void assertBadRequest(final XnatProjectdata project, final Map<String, String> params) {
        try {
            access.rejectConflictingProject(user, project, params);
            fail("Expected a 400 for " + params);
        } catch (BadRequestException expected) {
            assertEquals(400, expected.getHttpStatus());
        }
    }

    private static Map<String, String> singleParam(final String name, final String value) {
        final Map<String, String> params = new HashMap<>();
        params.put(name, value);
        return params;
    }
}
