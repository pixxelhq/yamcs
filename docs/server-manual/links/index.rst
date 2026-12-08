Data Links
==========

Data links represent special components that communicate with the target instrument or spacecraft. There are three types of data links: TM, TC and PP (processed parameters). TM and PP receive telemetry packets or parameters and inject them into the realtime or dump TM or PP streams. The TC data links subscribe to the realtime TC stream and send data to the external systems.

Data links can report on their status and can also be controlled by an operator to connect or disconnect from their data source.

Note that any Yamcs service can connect to external sources and inject data in the streams. Data links however, can report on their status using a predefined interface and can also be controlled to connect or disconnect from their data source.

Data links are defined in :file:`etc/yamcs.{instance}.yaml`. Example:

.. code-block:: yaml

    dataLinks:
      - name: tm_realtime
        class: org.yamcs.tctm.TcpTmDataLink
        enabledAtStartup: true
        stream: tm_realtime
        invalidPackets: DIVERT
        invalidPacketsStream: invalid_tm_stream
        ....

General configuration options.

name (string)
    **Required.** The name that will be assigned to the link. Each link needs a unique name; the name can be seen in the user interface and can be used for API calls.

class (string)
    **Required.** The name of the class implementing the link. The class has to implement the :javadoc:`~org.yamcs.tctm.Link` interface.

enabledAtStartup (boolean)
    If set to false, the link will be disabled at startup. When true, the link will be enabled at startup.

    If unset, the link's enabled/disabled state is restored from a previous run, defaulting to enabled.

tcActiveGate (boolean)
    TC links only. If set to true, the link has an *active* flag on top of enabled/disabled, and commands are sent through it only while it is both enabled and active. Default: false.

    The flag is set with the ``:activateTc`` and ``:deactivateTc`` link API calls (``ControlLinks`` privilege; both are written to the audit log) or from the link page in the web interface. Only one gated link per TC stream is active at a time: activating a link deactivates the other gated links on the same TC stream in the same step, so moving TC from one link to another is a single call and commands released during the move are not failed. The flag is not saved: after a restart no gated link is active until it is set again. Sublinks of a gated link follow its flag. If enabled links are skipped only because they are inactive, the command fails with the reason ``no active TC link``.

    Use this where an external controller decides which of several connected uplink paths carries commands, so a path can be connected ahead of time without commands going out through it.

stream (string)
    The name of the stream where the data is taken from or injected into.

tmStream (string)
    This is an alternative to *stream*; can be used for links serving more than one of TM, TC or PP (processed parameters).
    
tcStream (string)
     This is an alternative to *stream*; can be used for links serving more than one of TM, TC or PP.
    
ppStream (string)
     This is an alternative to *stream*; can be used for links serving more than one of TM, TC or PP.

invalidPackets (string)
    One of ``DROP``, ``PROCESS`` or ``DIVERT``. Used for TM links to specify what happens with the packets that the preprocessor decides are invalid:

    ``DROP`` means they are discarded.
    
    ``PROCESS`` means they are put on the normal stream (configured with the ``stream`` parameter), same like the valid packets.
    
    ``DIVERT`` means they are put on another stream specified by the option ``invalidPacketsStream``.

invalidPacketsStream (string)
    If ``invalidPackets`` is set to ``DIVERT``, this configures the stream where the packets are sent.

    TM links writing to a stream with ``deduplicate: true`` (see :doc:`../data-management/streams`) drop packets that already arrived within the window, usually over another link. The link API reports the number dropped per link as ``duplicateCount``; for a link with sublinks (such as a frame link and its virtual channels) it includes the sublinks, so it covers the whole path. Resetting the link counters resets it too.

updateSimulationTime (boolean)
    If set to true, the link will update the simulation time using the generation time of each packet received. The SimulationTimeService has to be configured for the instance, otherwise an error will be raised at startup.

Other options are link-specific and documented in their respective sections.

.. toctree::
    :maxdepth: 1
    :caption: Shared Functionality

    packet-input-stream/index
    packet-preprocessor/index
    command-postprocessor/index

.. toctree::
    :maxdepth: 1
    :caption: Link Implementations
    
    file-polling-tm-data-link
    tcp-tc-data-link
    tcp-tm-data-link
    tcp-tctm-data-link
    tse-data-link
    udp-parameter-data-link
    udp-tc-data-link
    udp-tm-data-link
    udp-tctm-data-link
    ccsds-frame-processing
    composed-ccsds-frame-links
    yamcs-cascading
