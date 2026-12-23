import React, { Component } from 'react';
import { registerTableBox, getTableBox, getSelfUrl, fetchTableByUrl, changeDocument } from 'be5-react';

// Default polling interval (seconds) when the query layout does not set 'autoRefresh'.
const DEFAULT_INTERVAL_SEC = 15;

/**
 * Table box that wraps the default 'dataTable' box with silent polling.
 *
 * be5 has no server push and no built-in table auto-update: the only manual
 * refresh is the reload icon gated to the SystemDeveloper role (Document
 * devtools), and operations trigger a single REFRESH_PARENT_DOCUMENT refresh
 * on completion. For tables showing asynchronously changing state (e.g.
 * workflow_runs status updated by nextflow tower callbacks while the user
 * watches the Workflows tab), this box re-fetches the table document every
 * N seconds and swaps it in ONLY when the data actually changed — unchanged
 * polls do not rebuild the DataTable (pagination, sorting and expanded
 * <details> log cells survive).
 *
 * Opt-in per query via layout:
 *   '{"tableBox":"autoRefreshTable", "autoRefresh":15}'  (seconds)
 * Polling is skipped while the browser tab is hidden; fetch errors (e.g.
 * expired session) are ignored — the next tick retries.
 */
class AutoRefreshTableBox extends Component
{
    constructor(props)
    {
        super(props);
        this.timer = null;
    }

    componentDidMount()
    {
        this.schedule();
    }

    componentWillUnmount()
    {
        if (this.timer)
            clearInterval(this.timer);
    }

    schedule()
    {
        if (this.timer)
            clearInterval(this.timer);
        const layout = (this.props.value && this.props.value.data && this.props.value.data.attributes.layout) || {};
        const sec = parseInt(layout.autoRefresh, 10) || DEFAULT_INTERVAL_SEC;
        this.timer = setInterval(() => this.poll(), sec * 1000);
    }

    poll()
    {
        if (document.hidden)
            return;
        const value = this.props.value;
        if (!value || !value.data)
            return;
        // The same URL the devtools reload button uses; the project card keeps
        // links.self patched with ___prjID (see ProjectCardTableBox).
        const self = getSelfUrl(value);
        if (!self)
            return;
        fetchTableByUrl(self, json =>
        {
            // Compare attributes only: the stored document's links.self is
            // patched by the project card (___prjID re-injection) while the
            // fresh response's links.self lacks it — comparing the whole data
            // would make every poll look "changed" and rebuild the table.
            if (json && json.data && value.data && json.data.attributes &&
                JSON.stringify(json.data.attributes) !== JSON.stringify(value.data.attributes))
                changeDocument(this.props.frontendParams.documentName,
                    { value: json, frontendParams: this.props.frontendParams });
        }, () =>
        {
            // Ignore polling errors silently; the next tick retries.
        });
    }

    render()
    {
        const Inner = getTableBox('dataTable');
        if (!Inner)
            return null;
        return <Inner {...this.props} />;
    }
}

registerTableBox('autoRefreshTable', AutoRefreshTableBox);

export default AutoRefreshTableBox;