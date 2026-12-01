<script lang="ts">
    import { onDestroy, onMount } from "svelte"
    import { activeDrawerTab, activePopup, language } from "../../../stores"
    import { Main } from "../../../../types/IPC/Main"
    import { requestMain } from "../../../IPC/main"
    import { newToast } from "../../../utils/common"
    import HymnList from "./HymnList.svelte"
    import HymnSearchBar from "./HymnSearchBar.svelte"
    import { deleteHymnById, getActiveCategoryId, getCategoryCounts, getHymnCategoryDisplay, hymnEditTarget, hymnItems, hymnLoadError, hymnLoading, hymnSelectedCategories, hymnSelectedId, initializeHymnsPreferences, insertSelectedHymnIntoSlides, loadHymns } from "./hymns"
    import Loader from "../../main/Loader.svelte"
    import MaterialButton from "../../inputs/MaterialButton.svelte"
    import T from "../../helpers/T.svelte"

    let confirmingReset = false
    let resetting = false

    $: counts = getCategoryCounts($hymnItems)
    $: activeCategory = getActiveCategoryId($hymnSelectedCategories)
    $: selectedHymn = $hymnItems.find((item) => item.id === $hymnSelectedId) || null

    function openAddHymn() {
        confirmingReset = false
        hymnEditTarget.set(null)
        activePopup.set("add_hymn")
    }

    function openEditHymn() {
        if (!selectedHymn) return
        confirmingReset = false
        hymnEditTarget.set(selectedHymn)
        activePopup.set("edit_hymn")
    }

    async function resetHymns() {
        if (!confirmingReset) {
            confirmingReset = true
            return
        }
        confirmingReset = false
        resetting = true
        const result = await requestMain(Main.RESET_HYMNS)
        resetting = false
        if (result?.success) {
            await loadHymns()
            newToast("hymns.reset_done")
        } else {
            newToast("hymns.load_error")
        }
    }

    function handleKeydown(event: KeyboardEvent) {
        if ($activeDrawerTab !== "hymns" || $activePopup) return
        if ((event.ctrlKey || event.metaKey) && event.key.toLowerCase() === "f") {
            event.preventDefault()
            window.dispatchEvent(new CustomEvent("hamro-hymns-focus-search"))
            return
        }

        if (event.key === "Delete" && !$activePopup && selectedHymn?.isCustom) {
            const activeElement = document.activeElement as HTMLElement | null
            if (activeElement?.tagName === "INPUT" || activeElement?.tagName === "TEXTAREA" || activeElement?.isContentEditable) return
            event.preventDefault()
            void deleteHymnById(selectedHymn.id)
            return
        }

        if (event.key === "Enter" && !(event.ctrlKey || event.metaKey)) {
            const activeElement = document.activeElement as HTMLElement | null
            if (activeElement?.tagName === "TEXTAREA") return
            if (activeElement?.closest("button")) return
            event.preventDefault()
            insertSelectedHymnIntoSlides()
        }
    }

    onMount(async () => {
        initializeHymnsPreferences()
        await loadHymns()
        window.addEventListener("keydown", handleKeydown)
    })

    onDestroy(() => {
        window.removeEventListener("keydown", handleKeydown)
    })
</script>

<div class="hymnsPanel">
    <div class="toolbar">
        <HymnSearchBar />

        <div class="toolbarActions">
            <MaterialButton variant="outlined" icon="add" iconSize={0.92} style="padding: 0.38rem 0.68rem; font-size: 0.83rem; min-height: 36px; height: 36px; border-radius: 8px; gap: 6px;" on:click={openAddHymn}>
                <T id="hymns.add_new" />
            </MaterialButton>
            <MaterialButton variant="outlined" icon="edit" iconSize={0.9} style="padding: 0.38rem 0.68rem; font-size: 0.83rem; min-height: 36px; height: 36px; border-radius: 8px; gap: 6px;" on:click={openEditHymn} disabled={!selectedHymn} white>
                <T id="hymns.edit_title" />
            </MaterialButton>
            {#if selectedHymn?.isCustom}
                <MaterialButton variant="outlined" icon="delete" iconSize={0.9} style="padding: 0.38rem 0.68rem; font-size: 0.83rem; min-height: 36px; height: 36px; border-radius: 8px; gap: 6px;" on:click={() => selectedHymn && deleteHymnById(selectedHymn.id)} white red>
                    <T id="hymns.delete_title" />
                </MaterialButton>
            {/if}
            <MaterialButton variant="outlined" icon="reset" iconSize={0.9} style="padding: 0.38rem 0.68rem; font-size: 0.83rem; min-height: 36px; height: 36px; border-radius: 8px; gap: 6px;" on:click={resetHymns} disabled={resetting} title="hymns.reset_confirm" white red>
                {#if confirmingReset}<T id="popup.continue" />?{:else}<T id="hymns.reset_original" />{/if}
            </MaterialButton>
            <div class="activeBadge">{getHymnCategoryDisplay(activeCategory, $language)} <span>{counts[activeCategory]}</span></div>
        </div>
    </div>

    {#if $hymnLoading}
        <div class="state"><Loader /></div>
    {:else if $hymnLoadError}
        <div class="state error"><T id="hymns.load_error" />: {$hymnLoadError}</div>
    {:else}
        <div class="resultsPane">
            <HymnList />
        </div>
    {/if}
</div>

<style>
    .hymnsPanel {
        display: flex;
        flex-direction: column;
        min-height: 0;
        height: 100%;
        background: linear-gradient(180deg, color-mix(in srgb, var(--primary-darkest) 88%, black 12%) 0%, var(--primary-darker) 100%);
    }

    .toolbar {
        display: flex;
        align-items: center;
        justify-content: space-between;
        flex-wrap: wrap;
        gap: 0.5rem;
        padding: 0.45rem 0.75rem;
        border-bottom: 1px solid var(--primary-lighter);
        background: linear-gradient(180deg, color-mix(in srgb, var(--primary-darkest) 92%, var(--secondary) 8%) 0%, color-mix(in srgb, var(--primary-darker) 94%, var(--secondary) 6%) 100%);
    }

    .toolbarActions {
        display: flex;
        align-items: center;
        gap: 0.4rem;
        flex-shrink: 0;
        flex-wrap: wrap;
    }

    .resultsPane {
        min-height: 0;
        flex: 1;
    }

    .state {
        display: flex;
        align-items: center;
        justify-content: center;
        min-height: 260px;
        padding: 2rem;
    }

    .activeBadge {
        display: inline-flex;
        align-items: center;
        gap: 0.45rem;
        height: 36px;
        padding: 0 0.72rem;
        border: 1px solid color-mix(in srgb, var(--secondary) 35%, var(--primary-lighter) 65%);
        border-radius: 999px;
        font-size: 0.8rem;
        white-space: nowrap;
        flex-shrink: 0;
        color: var(--text);
        background: color-mix(in srgb, var(--primary-darkest) 80%, black 20%);
    }

    .activeBadge span {
        color: var(--secondary);
        font-weight: 700;
    }

    .error {
        color: #ffb4a8;
    }
</style>
