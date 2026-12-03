package org.nrg.xnat.dicomweb.service.impl.strategy;

import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.nrg.xdat.om.XnatProjectdata;
import org.nrg.xft.security.UserI;
import org.nrg.xnat.DicomObjectIdentifier;
import org.nrg.xnat.dicomweb.exceptions.ForbiddenException;
import org.nrg.xnat.dicomweb.parser.Mime4jHybridParser.MultipartPart;
import org.nrg.xnat.dicomweb.service.FailedInstance;
import org.nrg.xnat.dicomweb.service.PinnedProjectIdentifier;
import org.nrg.xnat.dicomweb.service.StowProjectAccess;
import org.nrg.xnat.dicomweb.service.SuccessfulInstance;
import org.nrg.xnat.helpers.uri.URIManager;
import org.nrg.xnat.restlet.util.RequestUtil;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The site-wide (GradualDicomImporter) STOW-RS path: each instance's project is resolved and checked before import,
 * and the importer is pinned to the checked project.
 */
public class GradualDicomImporterStrategyTest {
    private static final String WRITABLE  = "WRITABLE";
    private static final String READ_ONLY = "READ_ONLY";

    private UserI                                  user;
    private StowProjectAccess                      access;
    private DicomObjectIdentifier<XnatProjectdata> siteIdentifier;
    private XnatProjectdata                        writable;
    private GradualDicomImporterStrategy           strategy;
    private byte[]                                 dicom;

    private final Set<String>              prearchiveUris = new HashSet<>();
    private final List<SuccessfulInstance> successes      = new ArrayList<>();
    private final List<FailedInstance>     failures       = new ArrayList<>();

    @Before
    @SuppressWarnings("unchecked")
    public void setUp() throws Exception {
        user = mock(UserI.class);
        when(user.getUsername()).thenReturn("someone");
        access = mock(StowProjectAccess.class);
        siteIdentifier = mock(DicomObjectIdentifier.class);
        writable = mock(XnatProjectdata.class);
        when(writable.getId()).thenReturn(WRITABLE);
        when(access.requireStorableProject(user, WRITABLE)).thenReturn(writable);
        when(access.requireStorableProject(user, READ_ONLY)).thenThrow(new ForbiddenException("Project", READ_ONLY));

        strategy = spy(new GradualDicomImporterStrategy(access));
        doReturn(siteIdentifier).when(strategy).getDicomObjectIdentifier();
        doReturn(Collections.singletonList("/prearchive/projects/X/20261202_000000000/session"))
                .when(strategy).importInstance(any(), any(), anyInt(), anyMap(), any());

        try (InputStream in = getClass().getResourceAsStream("/test-data/sample.dcm")) {
            dicom = readAll(in);
        }
    }

    @Test
    public void refusesAnInstanceRoutedToAProjectTheUserCannotEditWithoutImportingIt() throws Exception {
        when(access.resolveTargetProjectId(eq(user), anyMap(), any(), any())).thenReturn(READ_ONLY);

        strategy.importInstances(user, parts(1), new HashMap<>(), prearchiveUris, successes, failures);

        verify(strategy, never()).importInstance(any(), any(), anyInt(), anyMap(), any());
        assertEquals(1, failures.size());
        assertEquals(FailedInstance.NOT_AUTHORIZED, failures.get(0).getFailureReason());
        assertTrue(successes.isEmpty());
    }

    @Test
    @SuppressWarnings("unchecked")
    public void pinsTheImporterToTheCheckedProject() throws Exception {
        final Map<String, Object> params = new HashMap<>();
        params.put(URIManager.PROJECT_ID, WRITABLE);
        params.put(RequestUtil.DEST, "/prearchive/projects/" + WRITABLE);
        params.put("Custom-Processing", "true");
        when(access.resolveTargetProjectId(eq(user), anyMap(), any(), any())).thenReturn(WRITABLE);

        strategy.importInstances(user, parts(1), params, prearchiveUris, successes, failures);

        final ArgumentCaptor<Map<String, Object>> importParams = ArgumentCaptor.forClass(Map.class);
        final ArgumentCaptor<DicomObjectIdentifier<XnatProjectdata>> identifier = ArgumentCaptor.forClass(DicomObjectIdentifier.class);
        verify(strategy).importInstance(eq(user), any(), eq(0), importParams.capture(), identifier.capture());
        // No project parameter the importer could use instead of the identifier
        assertFalse(importParams.getValue().containsKey(URIManager.PROJECT_ID));
        assertFalse(importParams.getValue().containsKey(RequestUtil.DEST));
        assertEquals("true", importParams.getValue().get("Custom-Processing"));
        // The identifier answers with the checked project, whatever the instance's headers say
        assertTrue(identifier.getValue() instanceof PinnedProjectIdentifier);
        assertSame(writable, ((PinnedProjectIdentifier) identifier.getValue()).getProject(null));
        assertTrue(failures.isEmpty());
        assertEquals(1, successes.size());
    }

    @Test
    @SuppressWarnings("unchecked")
    public void pinsAnUnroutedInstanceToUnassigned() throws Exception {
        when(access.resolveTargetProjectId(eq(user), anyMap(), any(), any())).thenReturn(null);

        strategy.importInstances(user, parts(1), new HashMap<>(), prearchiveUris, successes, failures);

        final ArgumentCaptor<DicomObjectIdentifier<XnatProjectdata>> identifier = ArgumentCaptor.forClass(DicomObjectIdentifier.class);
        verify(strategy).importInstance(eq(user), any(), eq(0), anyMap(), identifier.capture());
        assertTrue(identifier.getValue() instanceof PinnedProjectIdentifier);
        assertNull(((PinnedProjectIdentifier) identifier.getValue()).getProject(null));
        verify(access, never()).requireStorableProject(any(), any());
    }

    @Test
    public void anErrorWorkingOutTheProjectFailsOnlyThatInstance() throws Exception {
        when(access.resolveTargetProjectId(eq(user), anyMap(), any(), any()))
                .thenThrow(new IllegalStateException("project cache unavailable"))
                .thenReturn(WRITABLE);

        strategy.importInstances(user, parts(2), new HashMap<>(), prearchiveUris, successes, failures);

        assertEquals(1, failures.size());
        assertEquals(0, failures.get(0).getInstanceIndex());
        assertEquals(FailedInstance.PROCESSING_FAILURE, failures.get(0).getFailureReason());
        // The response can say which instance failed
        assertTrue(failures.get(0).hasSopUids());
        verify(strategy, times(1)).importInstance(eq(user), any(), eq(1), anyMap(), any());
        assertEquals(1, successes.size());
    }

    private List<MultipartPart> parts(final int count) {
        final MultipartPart[] parts = new MultipartPart[count];
        for (int i = 0; i < count; i++) {
            parts[i] = new MultipartPart(dicom, "application/dicom", null, null);
        }
        return Arrays.asList(parts);
    }

    private static byte[] readAll(final InputStream in) throws Exception {
        final java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        final byte[] buffer = new byte[8192];
        int n;
        while ((n = in.read(buffer)) > 0) {
            out.write(buffer, 0, n);
        }
        return out.toByteArray();
    }
}
