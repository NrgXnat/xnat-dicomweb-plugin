/*
 * XNAT DICOMweb Plugin
 * Copyright (c) 2025 XNATWorks.
 * All rights reserved.
 */

package org.nrg.xnat.dicomweb.rest;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.nrg.xdat.om.XnatProjectdata;
import org.nrg.xdat.security.services.RoleHolder;
import org.nrg.xdat.security.services.UserManagementServiceI;
import org.nrg.xft.security.UserI;
import org.nrg.xnat.dicomweb.exceptions.BadRequestException;
import org.nrg.xnat.dicomweb.exceptions.ForbiddenException;
import org.nrg.xnat.dicomweb.service.StowProjectAccess;
import org.nrg.xnat.dicomweb.service.StowRsResult;
import org.nrg.xnat.dicomweb.service.StowRsService;
import org.nrg.xnat.helpers.uri.URIManager;
import org.nrg.xnat.restlet.util.RequestUtil;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import javax.servlet.http.HttpServletRequest;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * Unit tests for StowRsApi
 *
 * Note: Most STOW-RS functionality requires XNAT context and is tested via
 * integration tests in test-stowrs-suite.sh
 */
public class StowRsApiTest {

    private static final String PROJECT = "PATH_PROJECT";

    @Mock
    private UserManagementServiceI mockUserManagementService;

    @Mock
    private RoleHolder mockRoleHolder;

    @Mock
    private StowRsService mockStowRsService;

    @Mock
    private StowProjectAccess mockProjectAccess;

    @Mock
    private UserI mockUser;

    @Mock
    private HttpServletRequest mockRequest;

    private StowRsApi stowRsApi;

    @Before
    public void setUp() {
        MockitoAnnotations.initMocks(this);
        stowRsApi = new StowRsApi(mockUserManagementService, mockRoleHolder, mockStowRsService, mockProjectAccess);
        SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken(mockUser, null));
    }

    @After
    public void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    public void testApiInstantiation() {
        // Verify the API can be instantiated with mock services
        assertNotNull("StowRsApi should be instantiated", stowRsApi);
    }

    @Test
    public void refusesUserWhoMayNotStoreIntoTheProject() throws Exception {
        when(mockProjectAccess.requireStorableProject(mockUser, PROJECT))
                .thenThrow(new ForbiddenException("Project", PROJECT));

        try {
            stowRsApi.storeInstances(PROJECT, new HashMap<>(), mockRequest);
            fail("Expected ForbiddenException");
        } catch (ForbiddenException expected) {
            // nothing is stored
        }
        verify(mockStowRsService, never()).storeInstances(any(), anyMap(), any());
    }

    @Test
    @SuppressWarnings("unchecked")
    public void checksTheParametersAgainstTheUrlProjectAndStoresThere() throws Exception {
        final XnatProjectdata project = mock(XnatProjectdata.class);
        when(project.getId()).thenReturn(PROJECT);
        when(mockProjectAccess.requireStorableProject(mockUser, PROJECT)).thenReturn(project);
        when(mockStowRsService.storeInstances(eq(mockUser), anyMap(), eq(mockRequest)))
                .thenReturn(new StowRsResult(Collections.emptySet(), Collections.emptySet(), "[]", 0, null));

        final Map<String, String> queryParams = new HashMap<>();
        queryParams.put(URIManager.PROJECT_ID, PROJECT);
        queryParams.put(RequestUtil.DEST, "/prearchive/projects/" + PROJECT);
        queryParams.put("strategy", "DirectArchive");

        stowRsApi.storeInstances(PROJECT, queryParams, mockRequest);

        verify(mockProjectAccess).rejectConflictingProject(mockUser, project, queryParams);
        final ArgumentCaptor<Map<String, Object>> params = ArgumentCaptor.forClass(Map.class);
        verify(mockStowRsService).storeInstances(eq(mockUser), params.capture(), eq(mockRequest));
        assertEquals(PROJECT, params.getValue().get(URIManager.PROJECT_ID));
        assertFalse(params.getValue().containsKey(RequestUtil.DEST));
        assertEquals("DirectArchive", params.getValue().get("strategy"));
    }

    /**
     * The strategies, the Retrieve URLs and QIDO/WADO look projects up by ID, so an alias in the URL is passed on as
     * the project's ID.
     */
    @Test
    @SuppressWarnings("unchecked")
    public void storesUnderTheProjectIdWhenTheUrlHasAnAlias() throws Exception {
        final XnatProjectdata project = mock(XnatProjectdata.class);
        when(project.getId()).thenReturn(PROJECT);
        when(mockProjectAccess.requireStorableProject(mockUser, "ALIAS_OF_PROJECT")).thenReturn(project);
        when(mockStowRsService.storeInstances(eq(mockUser), anyMap(), eq(mockRequest)))
                .thenReturn(new StowRsResult(Collections.emptySet(), Collections.emptySet(), "[]", 0, null));

        stowRsApi.storeInstances("ALIAS_OF_PROJECT", new HashMap<>(), mockRequest);

        final ArgumentCaptor<Map<String, Object>> params = ArgumentCaptor.forClass(Map.class);
        verify(mockStowRsService).storeInstances(eq(mockUser), params.capture(), eq(mockRequest));
        assertEquals(PROJECT, params.getValue().get(URIManager.PROJECT_ID));
    }

    @Test
    public void rejectsParametersNamingAnotherProjectWithoutStoring() throws Exception {
        final XnatProjectdata project = mock(XnatProjectdata.class);
        when(mockProjectAccess.requireStorableProject(mockUser, PROJECT)).thenReturn(project);
        doThrow(new BadRequestException("names a different project"))
                .when(mockProjectAccess).rejectConflictingProject(eq(mockUser), eq(project), anyMap());

        final Map<String, String> queryParams = new HashMap<>();
        queryParams.put(URIManager.PROJECT_ID, "OTHER_PROJECT");
        try {
            stowRsApi.storeInstances(PROJECT, queryParams, mockRequest);
            fail("Expected BadRequestException");
        } catch (BadRequestException expected) {
            assertEquals(400, expected.getHttpStatus());
        }
        verify(mockStowRsService, never()).storeInstances(any(), anyMap(), any());
    }

    // Note: Full STOW-RS tests require XNAT context and are covered by:
    // - test-stowrs-suite.sh (7 integration tests)
    // - StowRsServiceImplTest (grouping logic tests)
    // - SuccessfulInstanceTest
    // - FailedInstanceTest
    // - Mime4jHybridParserTest (multipart parsing)
}
