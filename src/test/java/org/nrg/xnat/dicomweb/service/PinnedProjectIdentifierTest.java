package org.nrg.xnat.dicomweb.service;

import org.dcm4che3.data.Attributes;
import org.junit.Before;
import org.junit.Test;
import org.nrg.xdat.om.XnatProjectdata;
import org.nrg.xnat.DicomObjectIdentifier;

import java.util.SortedSet;
import java.util.TreeSet;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public class PinnedProjectIdentifierTest {
    private DicomObjectIdentifier<XnatProjectdata> site;
    private Attributes                             attributes;

    @Before
    @SuppressWarnings("unchecked")
    public void setUp() {
        site = mock(DicomObjectIdentifier.class);
        attributes = new Attributes();
        // Whatever the site's identifier would say about the instance, the pin wins
        when(site.getProject(attributes)).thenReturn(mock(XnatProjectdata.class));
    }

    @Test
    public void returnsThePinnedProjectWithoutAskingTheSiteIdentifier() {
        final XnatProjectdata checked = mock(XnatProjectdata.class);

        assertSame(checked, new PinnedProjectIdentifier(site, checked).getProject(attributes));
        verify(site, never()).getProject(attributes);
    }

    @Test
    public void returnsNoProjectForUnassigned() {
        assertNull(new PinnedProjectIdentifier(site, null).getProject(attributes));
        verify(site, never()).getProject(attributes);
    }

    @Test
    public void takesEverythingElseFromTheSiteIdentifier() {
        final SortedSet<Integer> tags = new TreeSet<>();
        tags.add(0x00100020);
        when(site.getSessionLabel(attributes)).thenReturn("SESSION");
        when(site.getSubjectLabel(attributes)).thenReturn("SUBJECT");
        when(site.getTags()).thenReturn(tags);
        when(site.requestsAutoarchive(attributes)).thenReturn(Boolean.TRUE);
        when(site.isCustomRoutingSupported()).thenReturn(true);

        final PinnedProjectIdentifier pinned = new PinnedProjectIdentifier(site, mock(XnatProjectdata.class));

        assertEquals("SESSION", pinned.getSessionLabel(attributes));
        assertEquals("SUBJECT", pinned.getSubjectLabel(attributes));
        assertSame(tags, pinned.getTags());
        assertEquals(Boolean.TRUE, pinned.requestsAutoarchive(attributes));
        assertTrue(pinned.isCustomRoutingSupported());
    }
}
