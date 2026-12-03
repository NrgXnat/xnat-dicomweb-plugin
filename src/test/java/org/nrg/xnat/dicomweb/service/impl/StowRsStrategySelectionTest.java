/*
 * XNAT DICOMweb Plugin
 * Copyright (c) 2026 XNATWorks.
 * All rights reserved.
 *
 * This software is distributed under the terms described in the LICENSE file.
 */

package org.nrg.xnat.dicomweb.service.impl;

import org.junit.Test;
import org.nrg.xnat.dicomweb.config.DicomWebPreferenceBean;
import org.nrg.xnat.dicomweb.config.DicomWebProperties;
import org.nrg.xnat.dicomweb.service.impl.strategy.DicomImportStrategy;
import org.nrg.xnat.dicomweb.service.impl.strategy.GradualDicomImporterStrategy;
import org.nrg.xnat.helpers.uri.URIManager;

import java.util.HashMap;
import java.util.Map;

import static org.junit.Assert.assertSame;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * DirectArchive is deprecated: it's used only when a request or the site's default strategy asks for it.
 */
public class StowRsStrategySelectionTest {
    private final DicomWebPreferenceBean preferences = mock(DicomWebPreferenceBean.class);
    private final DicomImportStrategy directArchive = mock(DicomImportStrategy.class);
    private final GradualDicomImporterStrategy gradual = mock(GradualDicomImporterStrategy.class);
    private final StowRsServiceImpl service =
            new StowRsServiceImpl(directArchive, gradual, new DicomWebProperties(preferences), preferences);

    private static Map<String, Object> projectRequest(final String strategy) {
        final Map<String, Object> params = new HashMap<>();
        params.put(URIManager.PROJECT_ID, "P1");
        if (strategy != null) {
            params.put("strategy", strategy);
        }
        return params;
    }

    @Test
    public void blankDefaultStrategyUsesGradualDicomImporterWhenDirectArchiveIsAvailable() {
        when(preferences.getDefaultStrategy()).thenReturn("");
        assertSame(gradual, service.selectStrategy(projectRequest(null)));

        when(preferences.getDefaultStrategy()).thenReturn(null);
        assertSame(gradual, service.selectStrategy(projectRequest(null)));
    }

    @Test
    public void directArchiveIsStillUsedWhenAskedFor() {
        when(preferences.getDefaultStrategy()).thenReturn("DirectArchive");
        assertSame(directArchive, service.selectStrategy(projectRequest(null)));

        when(preferences.getDefaultStrategy()).thenReturn("GradualDicomImporter");
        assertSame(directArchive, service.selectStrategy(projectRequest("DirectArchive")));
    }
}
