# curiousImages: performance review

No code was changed. "Measured" means I timed it. "From code" means I read it but did not time it.

## Summary

The database is mostly not the problem. The likely causes of slowness are thumbnail generation (how fast it runs and
when it is allowed to run), a few per-item lookups, and screens that do all their work before showing anything.

| #  | Issue                                                              | Impact | Effort          |
|----|--------------------------------------------------------------------|--------|-----------------|
| P1 | Thumbnails wait behind long jobs                                   | High   | Medium          |
| P2 | Thumbnail generation is slow (full-size, one at a time)            | High   | Small to medium |
| P3 | Thumbnails are generated for the whole view, not what is on screen | High   | Medium          |
| P4 | Duplicates screen loads on the UI thread                           | Medium | Small           |
| P5 | Tags query dominates large timeline views                          | Medium | Small to medium |
| P6 | One database query per item (albums, search, people, duplicates)   | Medium | Small           |
| P7 | Custom album and face picker build every tile                      | Medium | Medium          |
| P8 | Full-screen view: work on UI thread, no preloading                 | Medium | Small           |
| P9 | Smaller items                                                      | Low    | Small           |

## How it was measured

- A 2-CPU Linux sandbox, not your Windows machine. Compare the numbers with each other; don't expect the same values.
- Database: the app's repository classes and migrations on a file-based H2 with synthetic data (50,000 and 200,000
  items, about 100 per folder, 5 tags per item). Best of 3, warm cache.
- Image decoding: a synthetic 24-megapixel JPEG (8.9 MB), decoded with OpenCV from Python (not the app's Java build).
- Not measured: startup time, import, AI pipeline, memory use, real disks, scrolling smoothness.

| Operation                                             | 50k             | 200k            |
|-------------------------------------------------------|-----------------|-----------------|
| Timeline tree data                                    | 5 ms            | 7 ms            |
| Folder tree (one query per folder)                    | 55 ms           | 66 ms           |
| Open a folder (~100 items)                            | 3 ms            | 5 ms            |
| Timeline year, media rows (6k / 25k items)            | 25 ms           | 36 ms           |
| Same year, **tags**                                   | **196 ms**      | **612 ms**      |
| Same year, people / duplicate counts / thumbnail rows | 10 / 10 / 11 ms | 18 / 14 / 33 ms |
| 5,000-item album, one lookup per item                 | 175 ms          | 172 ms          |
| Same album, one batched lookup                        | 13 ms           | 14 ms           |
| Load all file rows (missing-file folder counts)       | 20 ms           | 217 ms          |

At 50k items: the Duplicates query takes 178 ms for 500 groups and 512 ms for 5,000 groups.

## P1. Thumbnails wait behind long jobs (from code)

`JobManager` has one worker thread (`util/async/jobs/JobManager.java`, `workerLoop`). Thumbnail jobs share it with
import, duplicate detection, the AI pipeline, model download and Locate files. While one of those runs, new folders show
no thumbnails until it finishes, which on a first import or AI run can be a very long time.

**Suggestion:** keep `JobManager` and its progress bar, but give thumbnail generation its own lane (a second worker for
jobs marked interactive). Check that concurrent writes with the running job are safe.

## P2. Thumbnail generation is slower than it needs to be

- **Full-size decode** (`util/ImageUtils.java`, `imreadRotated`): a 24 MP photo is decoded completely to produce a 512
  px thumbnail. Measured: full 146 ms, 1/4 size 84 ms, 1/8 size 72 ms.
- **One file at a time** (`ThumbnailGenerationJob.runImpl`, line 84). The class comment says resize and write are spread
  over a worker pool; the code does not do that. Measured, decoding only: 40 photos took 6.6 s on 1 thread and 3.3 s on
  2.

At 146 ms each, 10,000 photos need about 24 minutes for decoding alone on this machine.

**Suggestions**

1. For JPEG thumbnails use `IMREAD_REDUCED_COLOR_2/4/8`, picking the largest reduction that keeps the long edge at 512
   px or more. Test that EXIF rotation still applies. Keep full decode for face detection.
2. Do what the comment says: read files one at a time (kind to a hard disk) and decode/resize/write on a few threads.
   Limit how many are in flight, because each full 24 MP image takes about 70 MB per copy.

## P3. Work is not limited to what you see (from code)

`PhotoGridManager.createData` (line 116) queues every item without a thumbnail in the whole view, for example a full
year. The job then processes them sorted by path (line 72), so the tiles you are looking at may be done last. Scrolling
does not change the order. It also checks every file on disk (line 129), and checks each cached thumbnail file too,
before the grid appears. That is cheap on an SSD and can be seconds on a sleeping hard disk or network share.

**Suggestions**

- Let visible rows request their thumbnails first, then continue with the rest in the background.
- Show the grid first and check file presence afterwards, or only for visible tiles. (I added the whole-view check with
  missing-file tracking, so this one is mine.)

## P4. Duplicates screen freezes while loading (measured query, from code)

`DuplicatesController.activateDuplicatesView` (line 150) runs the query on the UI thread, and `DuplicateGroupRepository`
line 108 adds one query per duplicate file. 5,000 groups took 512 ms here, before any cells are built.

**Suggestion:** move it into `Flow.bg`, build the media objects from the joined rows, and load only the current group's
details.

## P5. Tags query (measured)

`PhotoTagRepository.findForPhotos` is several times slower than any other query for a year view: 612 ms for 25k items.

**Suggestion:** load tags only for tiles being shown (hover or right panel). If they are needed up front, fetch just IDs
and join the tag definitions in memory, so the same tag data is not read for every row.

## P6. One query per item (partly measured)

- `PhotoGridManager.loadPhotosForAlbum` (line 107)
- `LibraryController.onSearchClicked` (line 381)
- `PersonDetailController.loadPerson` (`findMediaByIdIn(List.of(id))` for each ID)
- `DuplicateGroupRepository` line 108

**Suggestion:** use one `findMediaByIdIn` and restore the order. Measured on 5,000 items: 172 ms down to 14 ms. This is
the cheapest fix in the list.

## P7. Screens that build every tile (measured tile cost)

The custom album "All" and "Undecided" views and the face picker put every item into a `FlowPane`, unlike the main grid,
which only builds visible rows. Loading `photo_cell.fxml` took about 0.9 s for 500 tiles and 3.8 s for 3,000 (JavaFX 11
here; layout and images are extra). `CustomAlbumController.renderUnrefined` also rebuilds all of them after removals and
some rating changes.

**Suggestion:** reuse the virtualized `GridController`, and update only the tiles that changed.

## P8. Full-screen view (from code)

`SlideshowController.showPhoto` queries the thumbnail row and checks the file on the UI thread, then decodes the
original at full size. Nothing is preloaded, so every arrow press waits for a full decode. A 24 MP image takes about 96
MB once loaded.

**Suggestion:** decode at about screen size (full size only when zooming), preload the next and previous photo, keep a
cache of 3 to 5.

## P9. Smaller items

- `MissingMediaService.recomputeFolders` (line 126) reloads every file on each change and at startup: 272 ms at 200k for
  one change. Recompute only the affected folders. (My code.)
- Folder tree does one query per folder. 66 ms at 2,000 folders, so only worth changing if you have far more.
- Import reads metadata and writes one file at a time (`domain/imports/ImportJob.java`). Batched transactions and
  parallel metadata reading would likely help; not measured.
- Filtered search takes the best `topK * 5` semantic matches and then filters (`SearchService`). Searching for a person
  or tag can miss matches that exist. This is a correctness issue more than a speed one.

## Suggested order

1. **Quick wins:** P6, P4, reduced-size decode (P2.1).
2. **Biggest felt difference:** P1, then P3.
3. **Then:** P2.2, P8, P7, P5.

Before P1 to P3, add timing logs around thumbnail generation and grid loading and try them on your real library.
