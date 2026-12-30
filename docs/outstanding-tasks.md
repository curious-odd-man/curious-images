# Performance monitoring.

I'd like to have performance monitoring built in.
- DB queries
- screen load times
- processing statistics
- anything else?

I was thinking about micrometer metrics, but I'm not sure how is best to do that, given that this is the UI app, and I don't want to expose metrics outside.
I see 2 approaches:
1. expose metrics in logs
2. save metrics into a database and make them visible/exportable in app.

But i'm open to suggestions how is the best to keep track of this even in prod.


# Custom album scene group merging.

The split by scene is not perfect. User needs an option to manually join scenes.
Let's add a new buttom near collapse button with arrows to 4 directions (up, dn,lf, rg)
User may drag this button over another group.
Release over other group merges 2 groups.
Right click during drag cancels action
Frame the drop target group on hover during drag.


# Triage grid view must fill space

In a triage grid view for custom album make images as large as possible to fit all on screen and keep as few blank space as possible.
Basically zoom in so that all group images are visible fully.
On moust hover - change cursor to clearly indicate that image may be dragged.

# Grid view icons

1. mp4 files have first icon as photo, but should have video icon
2. Don't you think that icons under photo pull too much attention? shold those only be visible when hovering over a photo? Or any other idea?

# Reveal in explorer does not work 

Opens "documents" instead of directory of image

# video processing shows output in console:

```
[mov,mp4,m4a,3gp,3g2,mj2 @ 000001bdd7254740] Skipping unhandled metadata com.android.video.temporal_layers_count of type 67
[mov,mp4,m4a,3gp,3g2,mj2 @ 000001bdd7254740] st: 0 edit list: 1 Missing key frame while searching for timestamp: 715
[mov,mp4,m4a,3gp,3g2,mj2 @ 000001bdd7254740] st: 0 edit list 1 Cannot find an index entry before timestamp: 715.
Input #0, mov,mp4,m4a,3gp,3g2,mj2, from 'D:\My Pictures\Foto\Family\Сын\video\20260515_203817.mp4':
  Metadata:
    major_brand     : mp42
    minor_version   : 0
    compatible_brands: isommp42
    creation_time   : 2026-05-15T17:38:26.000000Z
    com.android.version: 16
    com.android.capture.fps: 60.000000
    com.samsung.android.utc_offset: +0300
  Duration: 00:00:08.19, start: 0.000000, bitrate: 16048 kb/s
  Stream #0:0[0x1](eng): Video: hevc (Main) (hvc1 / 0x31637668), yuv420p(tv, bt709), 1920x1080, 15953 kb/s, 59.98 fps, 60 tbr, 90k tbn (default)
    Metadata:
      creation_time   : 2026-05-15T17:38:26.000000Z
      handler_name    : VideoHandle
      vendor_id       : [0][0][0][0]
    Side data:
      displaymatrix: rotation of -90.00 degrees
  Stream #0:1[0x2](eng): Audio: aac (LC) (mp4a / 0x6134706D), 48000 Hz, stereo, fltp, 256 kb/s (default)
    Metadata:
      creation_time   : 2026-05-15T17:38:26.000000Z
      handler_name    : SoundHandle
      vendor_id       : [0][0][0][0]
```