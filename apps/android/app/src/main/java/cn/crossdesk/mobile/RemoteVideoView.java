package cn.crossdesk.mobile;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.PixelCopy;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.FrameLayout;

@android.annotation.SuppressLint("ViewConstructor") // Constructed only with a live session, never from XML.
final class RemoteVideoView extends FrameLayout implements SurfaceHolder.Callback {
    private final SurfaceView video;
    private int preferredFrameRate;
    private final Cursor cursor;
    private final NativeSession session;
    final RemoteMouseInput mouseInput;
    java.util.function.IntConsumer videoBottomChanged;
    Runnable remoteFocusChanged;
    private VirtualMouseBar virtualMouse;
    private float virtualX = Float.NaN, virtualY, barMaxX, barMaxY;
    private boolean showHardwareCursor;

    /** 远端指针发送口；测试用内存记录替换，避免连接真实会话。 */
    interface PointerSink { void pointer(float x, float y, int flag, int wheel); }
    PointerSink pointerSink;

    private final GestureDetector gestures;
    private final int dragSlop;
    private final RemoteViewport viewport = new RemoteViewport();
    private final RemoteViewport pictureInPictureViewport = new RemoteViewport();
    private boolean pictureInPicture;
    private int frameWidth = 16, frameHeight = 9;
    private float x = .5f, y = .5f;
    private final TwoFingerScroll scroll;
    private final TwoFingerGesture twoFingerGesture;
    private final TwoFingerTap twoFingerTap;
    private float rightClickX, rightClickY;
    private boolean dragging, multiFinger, relative, viewportPanActive;
    private float lastX,lastY,gestureX,gestureY;
    private float pinchSpan;
    private long touchRevision;
    private boolean suppressPointerGesture;
    private static final int NO_MOUSE = Integer.MIN_VALUE;
    private int hardwareDragDevice = NO_MOUSE;
    private enum TrackpadPress { NONE, PENDING, DRAGGING }
    private TrackpadPress trackpadPress = TrackpadPress.NONE;
    private float trackpadDownX, trackpadDownY;
    private int buttonsMissingFromState;
    private float wheelX, wheelY;
    private boolean gameMode, nativeTouch;
    private final java.util.Set<Integer> contacts = new java.util.HashSet<>();

    void positionMouseBar(VirtualMouseBar bar, float maxX, float maxY) {
        if (bar == null && virtualMouse == null) return;
        twoFingerTap.cancel();
        virtualMouse = bar;
        viewport.setMouseBarVisible(bar != null);
        barMaxX = Math.max(0, maxX);
        barMaxY = Math.max(0, maxY);
        if (bar == null) viewport.constrainOffset();
        applyViewport();
    }

    private void aimMouseBar() {
        if (virtualMouse != null && !Float.isNaN(virtualX)) {
            showHardwareCursor = false;
            if (x != virtualX || y != virtualY) mouseInput.move(virtualX, virtualY);
            cursor.invalidate();
        }
    }

    void moveMouseBar(float dx, float dy) {
        if (virtualMouse == null || viewport.width() <= 0 || viewport.height() <= 0) return;
        virtualX = Math.max(0, Math.min(1, virtualX + dx / viewport.width()));
        virtualY = Math.max(0, Math.min(1, virtualY + dy / viewport.height()));
        applyViewport();
        aimMouseBar();
    }

    boolean nativeTouchEnabled() { return nativeTouch; }
    void setNativeTouch(boolean enabled) {
        releaseMouse();
        nativeTouch = enabled && session.supportsNativeTouch();
    }
    private void cancelContacts() {
        if (contacts.isEmpty()) return;
        contacts.clear();
        session.touch(new float[0]);
    }
    private void nativeTouch(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_CANCEL) { cancelContacts(); return; }
        float[] frame = new float[4 * Math.min(event.getPointerCount(), 10)];
        int size = 0;
        for (int i = 0; i < event.getPointerCount(); i++) {
            if (event.getToolType(i) != MotionEvent.TOOL_TYPE_FINGER) continue;
            int id = event.getPointerId(i);
            float px = event.getX(i), py = event.getY(i);
            int phase = 1;
            if (action != MotionEvent.ACTION_MOVE) {
                if (i != event.getActionIndex()) continue;
                if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) {
                    if (!viewport.contains(px, py) || contacts.size() >= 10 || !contacts.add(id)) continue;
                    if (contacts.size() == 1 && remoteFocusChanged != null) remoteFocusChanged.run();
                    phase = 0;
                } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP) {
                    phase = 2;
                } else continue;
            }
            if (!contacts.contains(id)) continue;
            frame[size++] = id;
            frame[size++] = phase;
            frame[size++] = viewport.normalizedX(px);
            frame[size++] = viewport.normalizedY(py);
            if (phase == 2) contacts.remove(id);
        }
        if (size > 0) session.touch(size == frame.length ? frame : java.util.Arrays.copyOf(frame, size));
    }
    void refreshCursorVisibility() {
        boolean hide = pictureInPicture || (gameMode && session.supportsRelativeMouse());
        cursor.setVisibility(hide ? GONE : VISIBLE);
    }
    void setGameMode(boolean active) {
        releaseMouse();
        gameMode = active;
        refreshCursorVisibility();
    }
    void setRelative(boolean value) { releaseMouse(); relative=value; }
    void setFixedPicture(boolean value) { twoFingerTap.cancel(); viewport.setFixedPicture(value); }
    void setPictureInPicture(boolean value) {
        if(pictureInPicture==value)return;
        releaseMouse();pictureInPicture=value;refreshCursorVisibility();fit();
    }
    Rect pictureInPictureBounds() {
        Rect bounds=new Rect();video.getGlobalVisibleRect(bounds);return bounds;
    }
    void releaseMouse() {
        twoFingerTap.cancel();
        clearHardwarePress();
        wheelX = wheelY = 0;
        cancelContacts();
        mouseInput.releaseAll();
        dragging = false;
        suppressPointerGesture = true;
    }
    private boolean suppressPointerGesture() {
        return suppressPointerGesture || mouseInput.hasVirtualButton() || touchRevision != mouseInput.revision();
    }
    RemoteVideoView(Context context, NativeSession session) {
        super(context); this.session = session;
        // 手势滚轮不经过 mouseInput，单独留一个可替换的发送口供 View 测试记录。
        pointerSink = (px, py, flag, wheel) -> session.pointer(px, py, flag, wheel);
        float density = getResources().getDisplayMetrics().density;
        // 32dp 一格滚轮，比旧的 16dp 更接近桌面滚动的手感。
        scroll = new TwoFingerScroll(32 * density);
        // 指距阈值高于平移阈值，避免两指自然滑动时轻微错开就触发缩放。
        twoFingerGesture = new TwoFingerGesture(14 * density, 18 * density);
        // 轻点位移小于滚轮门槛，初值需与滚动、捏合一起在真机校准。
        twoFingerTap = new TwoFingerTap(10 * density);
        mouseInput = new RemoteMouseInput(this::sendMouse);
        mouseInput.relativeMotion = this::moveRelative;
        setBackgroundColor(Color.BLACK);
        video = new SurfaceView(context); video.getHolder().addCallback(this);
        addView(video, new LayoutParams(1, 1, android.view.Gravity.CENTER));
        mouseInput.aimVirtualPointer = this::aimMouseBar;
        cursor = new Cursor(context);
        // Keep input in container coordinates so transforms never move its hit area.
        addView(cursor, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        gestures = new GestureDetector(context, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent e) { return point(e); }
            @Override public boolean onSingleTapUp(MotionEvent e) {
                if (!multiFinger && !suppressPointerGesture() && point(e)) cursor.performClick(); return true;
            }
            @Override public void onLongPress(MotionEvent e) {
                if (!multiFinger && !dragging && !suppressPointerGesture() && point(e)) {
                    twoFingerTap.cancel();
                    click(3, 4);
                }
            }
            @Override public boolean onScroll(MotionEvent first, MotionEvent current, float dx, float dy) {
                if (multiFinger) return true;
                twoFingerTap.cancel();
                if (!usesRelativeMotion(current) && !dragging && !suppressPointerGesture()) {
                    if (!point(first)) return true;
                    mouseInput.gestureLeft(true); dragging = true;
                }
                if (virtualMouse != null && !relative && !mouseInput.hasVirtualButton()) {
                    virtualX = viewport.normalizedX(current.getX());
                    virtualY = viewport.normalizedY(current.getY());
                    applyViewport();
                    aimMouseBar();
                } else point(current);
                return true;
            }
        });
        // Let the remote desktop detect double-clicks; the default listener consumes the second tap.
        gestures.setOnDoubleTapListener(null);
        dragSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        cursor.setOnGenericMotionListener((v, event) -> {
            if (isMouse(event)) return hardwareMouse(event);
            if (!point(event)) return true;
            if (event.getActionMasked() == MotionEvent.ACTION_SCROLL) {
                float delta = event.getAxisValue(MotionEvent.AXIS_VSCROLL);
                if (delta != 0) session.pointer(x, y, 7, delta > 0 ? 1 : -1);
            }
            return true;
        });
        setContentDescription(L10n.tr("远程桌面：轻触点击，拖动移动，长按或双指轻点右键，双指捏合缩放，双指滑动滚动，放大后三指拖动画面"));
    }
    void videoSize(int width, int height) {
        if (width <= 0 || height <= 0) return;
        frameWidth = width; frameHeight = height; fit();
    }
    void resetViewport() { releaseMouse(); viewport.reset(); applyViewport(); }
    void zoomLocally(float factor) {
        // 面板缩放只改变视口；这里不能调用可能补发释放事件的 resetViewport()。
        if(factor==0)viewport.reset();
        else viewport.zoomBy(factor,getWidth()/2f,getHeight()/2f);
        applyViewport();
    }
    void copyControlBackdrop(Rect region,java.util.function.BiConsumer<Bitmap,Rect> completion){
        Surface surface=video.getHolder().getSurface();
        float width=viewport.width(),height=viewport.height();
        Rect buffer=video.getHolder().getSurfaceFrame();
        if(!surface.isValid()||width<=0||height<=0||buffer.isEmpty())return;
        float left=viewport.left(),top=viewport.top();
        Rect overlap=new Rect(Math.round(left),Math.round(top),Math.round(left+width),Math.round(top+height));
        if(!overlap.intersect(region))return;
        // 只采样抽屉背后的画面，以小图做模糊；不抓控制区、键盘或其他窗口。
        // Surface 缓冲区按本地适配尺寸布局，不能拿远端帧分辨率当作采样坐标。
        Rect source=new Rect(Math.max(0,(int)((overlap.left-left)*buffer.width()/width)),
                Math.max(0,(int)((overlap.top-top)*buffer.height()/height)),
                Math.min(buffer.width(),Math.round((overlap.right-left)*buffer.width()/width)),
                Math.min(buffer.height(),Math.round((overlap.bottom-top)*buffer.height()/height)));
        if(source.isEmpty())return;
        Bitmap bitmap=Bitmap.createBitmap(Math.max(1,overlap.width()/4),Math.max(1,overlap.height()/4),Bitmap.Config.ARGB_8888);
        try{
            PixelCopy.request(surface,source,bitmap,result->{
                if(result==PixelCopy.SUCCESS)completion.accept(bitmap,overlap);else bitmap.recycle();
            },new Handler(Looper.getMainLooper()));
        }catch(IllegalArgumentException error){bitmap.recycle();}
    }
    void setKeyboardInset(int inset) {
        if (viewport.setKeyboardInset(inset)) {
            twoFingerTap.cancel();
            applyViewport();
        }
    }
    static Rect previewCrop(int width,int height){
        int w=width,h=height;
        if((long)width*RemotePreviewStore.HEIGHT>(long)height*RemotePreviewStore.WIDTH)w=Math.max(1,height*RemotePreviewStore.WIDTH/RemotePreviewStore.HEIGHT);
        else h=Math.max(1,width*RemotePreviewStore.HEIGHT/RemotePreviewStore.WIDTH);
        return new Rect((width-w)/2,(height-h)/2,(width+w)/2,(height+h)/2);
    }
    void capturePreview(java.util.function.Consumer<Bitmap> completion){
        // Copy only the decoded-video Surface, excluding cursor, controls, keyboard and black margins.
        if(!isAttachedToWindow()||!video.getHolder().getSurface().isValid()){completion.accept(null);return;}
        Bitmap image=Bitmap.createBitmap(RemotePreviewStore.WIDTH,RemotePreviewStore.HEIGHT,Bitmap.Config.ARGB_8888);
        try{
            PixelCopy.request(video.getHolder().getSurface(),previewCrop(frameWidth,frameHeight),image,result->{
                if(result==PixelCopy.SUCCESS)completion.accept(image);else{image.recycle();completion.accept(null);}
            },new Handler(Looper.getMainLooper()));
        }catch(IllegalArgumentException error){image.recycle();completion.accept(null);}
    }
    private void fit() {
        twoFingerTap.cancel();
        if (getWidth() == 0 || getHeight() == 0) return;
        RemoteViewport active=pictureInPicture?pictureInPictureViewport:viewport;
        active.fit(getWidth(), getHeight(), frameWidth, frameHeight);
        video.setLayoutParams(new LayoutParams(active.baseWidth(),active.baseHeight(),android.view.Gravity.CENTER));
        applyViewport();
    }
    private void applyViewport() {
        // Transform the existing Surface without enlarging its decoder buffers.
        RemoteViewport active=pictureInPicture?pictureInPictureViewport:viewport;
        if (virtualMouse != null && !pictureInPicture && active.width() > 0) {
            float lift = virtualMouse.pointerLift;
            float tipMaxY = Math.max(0, barMaxY - lift);
            if (Float.isNaN(virtualX)) {
                float density = getResources().getDisplayMetrics().density;
                virtualX = active.normalizedX(barMaxX - 8 * density);
                virtualY = active.normalizedY(tipMaxY - 16 * density);
            }
            if (!active.fixedPicture()) active.fitMouseBar(virtualX, virtualY, barMaxX, tipMaxY);
            float barX = active.left() + virtualX * active.width();
            float tipY = active.top() + virtualY * active.height();
            float barY = tipY + lift;
            if (active.fixedPicture()) {
                // Dock the keys above the pointer when they no longer fit below it.
                // Only the bar is constrained. The remote hotspot can reach every pixel.
                float above = tipY - lift - virtualMouse.getLayoutParams().height;
                if (barY > barMaxY && above >= 0) barY = above;
                barX = Math.max(0, Math.min(barMaxX, barX));
                barY = Math.max(0, Math.min(barMaxY, barY));
            }
            virtualMouse.setTranslationX(barX);
            virtualMouse.setTranslationY(barY);
        }
        video.setScaleX(active.displayScale()); video.setScaleY(active.displayScale());
        video.setTranslationX(active.offsetX()); video.setTranslationY(active.translationY());
        mouseInput.viewportWidth = active.width(); mouseInput.viewportHeight = active.height();
        if (videoBottomChanged != null) videoBottomChanged.accept(Math.round(active.top() + active.height()));
        cursor.invalidate();
    }
    private void sendMouse(float x, float y, int flag, int wheel) {
        this.x = x; this.y = y;
        if((flag==1||flag==3||flag==5)&&remoteFocusChanged!=null)remoteFocusChanged.run();
        session.pointer(x,y,flag,wheel);
        cursor.invalidate();
    }
    /** 滚轮发送目标：显示虚拟鼠标时以屏上指针为准，相对模式保留当前光标。 */
    private void sendWheel(int flag, int steps) {
        if (steps == 0) return;
        // 捏合会重新映射虚拟指针，用缩放前的 x/y 会把滚轮发到另一个区域。
        boolean bar = virtualMouse != null && !Float.isNaN(virtualX);
        pointerSink.pointer(bar ? virtualX : x, bar ? virtualY : y, flag, steps);
    }
    @Override protected void onSizeChanged(int w,int h,int oldw,int oldh) {
        twoFingerTap.cancel();
        cancelContacts();
        post(this::fit);
    }
    private void moveRelative(float dx, float dy) {
        if (pictureInPicture || viewport.width() <= 0 || viewport.height() <= 0) return;
        if (!Float.isFinite(dx) || !Float.isFinite(dy) || (dx == 0 && dy == 0)) return;
        if (virtualMouse != null) { moveMouseBar(dx, dy); return; }
        float nextX = Math.max(0, Math.min(1, x + dx / viewport.width()));
        float nextY = Math.max(0, Math.min(1, y + dy / viewport.height()));
        viewport.panForPointer(nextX, nextY, y, dy, 18 * getResources().getDisplayMetrics().density);
        applyViewport();
        mouseInput.move(nextX, nextY);
    }
    private boolean usesRelativeMotion(MotionEvent event) {
        return relative && !isMouse(event);
    }
    private boolean point(MotionEvent e) {
        if (gameMode) return false;
        boolean hardware = isMouse(e);
        boolean touchpad = usesRelativeMotion(e) || (virtualMouse != null && !hardware);
        showHardwareCursor = hardware;
        float px=e.getX(),py=e.getY();
        if (!touchpad && !viewport.contains(px,py)) return false;
        if(touchpad){
            if(e.getActionMasked()==MotionEvent.ACTION_MOVE){
                moveRelative(px-lastX,py-lastY);
                lastX=px;lastY=py;
                return true;
            }
        }else{
            int action = e.getActionMasked();
            if ((action == MotionEvent.ACTION_MOVE || action == MotionEvent.ACTION_HOVER_MOVE) &&
                    (px != lastX || py != lastY) &&
                    viewport.panForAbsolutePointer(px, py, 18 * getResources().getDisplayMetrics().density)) {
                applyViewport();
            }
            x=viewport.normalizedX(px);
            y=viewport.normalizedY(py);
        }
        lastX=px;lastY=py;
        if (virtualMouse != null && !hardware) { aimMouseBar(); return true; }
        mouseInput.move(x,y); cursor.invalidate();
        return true;
    }
    private void click(int down, int up) { mouseInput.click(down,up); }
    private boolean isMouse(MotionEvent event) {
        return event.getToolType(0) == MotionEvent.TOOL_TYPE_MOUSE ||
            event.isFromSource(android.view.InputDevice.SOURCE_MOUSE);
    }

    void inputDeviceRemoved(int id) {
        if (hardwareDragDevice == id) {
            mouseInput.hardwareButtons(0);
            clearHardwarePress();
        }
    }

    private void clearHardwarePress() {
        hardwareDragDevice = NO_MOUSE;
        trackpadPress = TrackpadPress.NONE;
        buttonsMissingFromState = 0;
    }

    private void pressTrackpadPrimary() {
        float startX = viewport.normalizedX(trackpadDownX);
        float startY = viewport.normalizedY(trackpadDownY);
        if (x != startX || y != startY) mouseInput.move(startX, startY);
        mouseInput.hardwareButtons(MotionEvent.BUTTON_PRIMARY);
    }

    private boolean hardwareMouse(MotionEvent event) {
        if (pictureInPicture || gameMode || !hasWindowFocus()) return false;
        int action = event.getActionMasked();
        int device = event.getDeviceId();
        if (action == MotionEvent.ACTION_CANCEL || action == MotionEvent.ACTION_UP) {
            if (hardwareDragDevice == device) {
                if (action == MotionEvent.ACTION_UP) {
                    if (trackpadPress == TrackpadPress.PENDING) pressTrackpadPrimary();
                    point(event);
                }
                mouseInput.hardwareButtons(0);
                clearHardwarePress();
            }
            return true;
        }
        if (action == MotionEvent.ACTION_MOVE && hardwareDragDevice == device &&
                trackpadPress != TrackpadPress.NONE && event.getButtonState() == 0) {
            if (trackpadPress == TrackpadPress.PENDING) {
                if (Math.hypot(event.getX() - trackpadDownX, event.getY() - trackpadDownY) <= dragSlop) return true;
                pressTrackpadPrimary();
                trackpadPress = TrackpadPress.DRAGGING;
            }
            point(event);
            return true;
        }
        boolean inside = point(event);
        if (action == MotionEvent.ACTION_SCROLL && inside) {
            wheelX += event.getAxisValue(MotionEvent.AXIS_HSCROLL);
            wheelY += event.getAxisValue(MotionEvent.AXIS_VSCROLL);
            int dx = (int) wheelX, dy = (int) wheelY;
            mouseInput.hardwareScroll(dx, dy);
            wheelX -= dx;
            wheelY -= dy;
        } else if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_BUTTON_PRESS ||
                   action == MotionEvent.ACTION_MOVE || action == MotionEvent.ACTION_BUTTON_RELEASE) {
            if (inside && (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_BUTTON_PRESS)) {
                if (hardwareDragDevice != device) {
                    mouseInput.hardwareButtons(0);
                    clearHardwarePress();
                }
                hardwareDragDevice = device;
                // A buttonless DOWN can precede either a tap or an explicit secondary press.
                if (action == MotionEvent.ACTION_DOWN && event.getButtonState() == 0) {
                    trackpadDownX = event.getX();
                    trackpadDownY = event.getY();
                    trackpadPress = TrackpadPress.PENDING;
                    return true;
                }
            }
            if (hardwareDragDevice == device) {
                trackpadPress = TrackpadPress.NONE;
                int buttons = event.getButtonState();
                if (action == MotionEvent.ACTION_BUTTON_PRESS) {
                    buttonsMissingFromState |= event.getActionButton() & ~buttons;
                } else if (action == MotionEvent.ACTION_BUTTON_RELEASE) {
                    buttonsMissingFromState &= ~event.getActionButton();
                    buttons &= ~event.getActionButton();
                }
                buttons |= buttonsMissingFromState;
                buttons &= MotionEvent.BUTTON_PRIMARY | MotionEvent.BUTTON_SECONDARY | MotionEvent.BUTTON_TERTIARY;
                mouseInput.hardwareButtons(buttons);
                if (buttons == 0) clearHardwarePress();
            }
        }
        return true;
    }
    private boolean touch(MotionEvent e) {
        if (isMouse(e)) return hardwareMouse(e);
        if (!pictureInPicture && !gameMode && nativeTouchEnabled() && session.supportsNativeTouch()
                && e.getToolType(0) == MotionEvent.TOOL_TYPE_FINGER) {
            nativeTouch(e);
            return true;
        }
        int action = e.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            multiFinger = viewportPanActive = false;
            scroll.reset();
            touchRevision = mouseInput.revision();
            suppressPointerGesture = mouseInput.hasVirtualButton();
            twoFingerTap.begin(e.getPointerId(0), e.getX(), e.getY(), e.getEventTime());
        }
        if (pictureInPicture || gameMode || suppressPointerGesture()) twoFingerTap.cancel();
        updateTwoFingerTap(e);
        if (action == MotionEvent.ACTION_POINTER_DOWN) {
            if (dragging) { mouseInput.gestureLeft(false); dragging = false; }
            multiFinger = true;
            MotionEvent cancel = MotionEvent.obtain(e); cancel.setAction(MotionEvent.ACTION_CANCEL);
            gestures.onTouchEvent(cancel); cancel.recycle();
        }
        if (multiFinger && e.getPointerCount() >= 2 && (action == MotionEvent.ACTION_MOVE ||
                action == MotionEvent.ACTION_POINTER_DOWN || action == MotionEvent.ACTION_POINTER_UP)) {
            updateMultiFingerGesture(e);
        } else if (!multiFinger) {
            gestures.onTouchEvent(e);
        }
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            if (dragging) mouseInput.gestureLeft(false);
            // 抬手时补发不足一格的短滑，整段 30dp 的滑动不再被 32dp 一格吞掉。
            if (action == MotionEvent.ACTION_UP && multiFinger) {
                sendWheel(8, scroll.flushHorizontal());
                sendWheel(7, scroll.flushVertical());
            }
            dragging = multiFinger = viewportPanActive = false;
            viewport.finishGesture(); applyViewport();
        }
        return true;
    }
    private void updateTwoFingerTap(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_CANCEL) {
            twoFingerTap.cancel();
            return;
        }
        // 合并的历史采样也要检查，手指越界后回到落点不能恢复轻点资格。
        for (int h = 0; h < event.getHistorySize(); h++) {
            for (int i = 0; i < event.getPointerCount(); i++) {
                twoFingerTap.move(event.getPointerId(i), event.getHistoricalX(i, h),
                        event.getHistoricalY(i, h), event.getHistoricalEventTime(h));
            }
        }
        if (action == MotionEvent.ACTION_POINTER_DOWN) {
            if (dragging || event.getPointerCount() != 2) {
                twoFingerTap.cancel();
                return;
            }
            int added = event.getActionIndex(), first = 1 - added;
            twoFingerTap.add(event.getPointerId(added), event.getX(added), event.getY(added),
                    event.getX(first), event.getY(first), event.getEventTime());
            float centerX = twoFingerTap.centerX(), centerY = twoFingerTap.centerY();
            if (!viewport.contains(centerX, centerY)) twoFingerTap.cancel();
            rightClickX = viewport.normalizedX(centerX);
            rightClickY = viewport.normalizedY(centerY);
            return;
        }
        for (int i = 0; i < event.getPointerCount(); i++) {
            twoFingerTap.move(event.getPointerId(i), event.getX(i), event.getY(i), event.getEventTime());
        }
        if (action == MotionEvent.ACTION_POINTER_UP || action == MotionEvent.ACTION_UP) {
            int lifted = event.getActionIndex();
            if (twoFingerTap.lift(event.getPointerId(lifted), event.getX(lifted),
                    event.getY(lifted), event.getEventTime())) {
                showHardwareCursor = false;
                if (virtualMouse != null) aimMouseBar();
                else if (!relative) mouseInput.move(rightClickX, rightClickY);
                click(3, 4);
            }
        }
    }

    private void updateMultiFingerGesture(MotionEvent event) {
        int action = event.getActionMasked();
        int lifted = action == MotionEvent.ACTION_POINTER_UP ? event.getActionIndex() : -1;
        int count = event.getPointerCount() - (lifted >= 0 ? 1 : 0);
        // 只剩一指时结束多指动作，下一次触点加入时再建立基线。
        if (count < 2) return;
        float focusX = 0, focusY = 0;
        for (int i = 0; i < event.getPointerCount(); i++) {
            if (i == lifted) continue;
            focusX += event.getX(i);
            focusY += event.getY(i);
        }
        focusX /= count;
        focusY /= count;
        float span = 0;
        int first = -1, second = -1;
        for (int i = 0; i < event.getPointerCount(); i++) {
            if (i == lifted) continue;
            if (first < 0) first = i; else if (second < 0) second = i;
            if (count == 2) span += (float) Math.hypot(event.getX(i) - focusX, event.getY(i) - focusY);
        }
        span = Math.max(1f, span);
        boolean canMoveViewport = !mouseInput.hasVirtualButton() && viewport.width() > 0;
        if (action == MotionEvent.ACTION_MOVE && canMoveViewport) {
            moveMultiFingerGesture(focusX, focusY, span,
                    event.getX(first), event.getY(first), event.getX(second), event.getY(second));
        } else {
            // 触点变化或输入受阻时重建基线，避免从滚轮切换到平移时画面跳动。
            twoFingerGesture.begin(count,
                    event.getX(first), event.getY(first), event.getX(second), event.getY(second));
            pinchSpan = span;
            viewportPanActive = false;
            scroll.reset();
            gestureX = focusX;
            gestureY = focusY;
        }
    }
    private void moveMultiFingerGesture(float focusX, float focusY, float span,
                                        float x1, float y1, float x2, float y2) {
        TwoFingerGesture.Mode mode = twoFingerGesture.update(x1, y1, x2, y2);
        // 首次判定时保留此前的净位移，避免滚轮第一格额外延迟。
        if (mode == TwoFingerGesture.Mode.UNDECIDED) return;
        twoFingerTap.cancel();

        float previousFocalX = gestureX, previousFocalY = gestureY;
        float moveX = focusX - gestureX, moveY = focusY - gestureY;
        gestureX = focusX;
        gestureY = focusY;
        boolean inside = viewport.contains(focusX, focusY);

        if (mode == TwoFingerGesture.Mode.SCROLL) {
            if (inside) {
                scroll.add(-moveX, moveY);
                sendWheel(8, scroll.takeHorizontal());
                sendWheel(7, scroll.takeVertical());
            }
            return;
        }

        // 捏合可以从黑边开始，平移需从放大的画面上起步。
        if (mode == TwoFingerGesture.Mode.PAN && (!viewport.isZoomed() || (!viewportPanActive && !inside))) return;
        float tipX = viewport.left() + virtualX * viewport.width();
        float tipY = viewport.top() + virtualY * viewport.height();
        if (mode == TwoFingerGesture.Mode.PINCH) {
            viewport.zoomBy(span / pinchSpan, previousFocalX, previousFocalY);
            // 一指固定、另一指拉伸时质心会移动；补偿这段位移，固定手指下的内容才不漂。
            viewport.panBy(moveX, moveY);
            pinchSpan = span;
        } else {
            viewportPanActive = true;
            viewport.panBy(moveX, moveY);
        }
        if (virtualMouse != null) {
            virtualX = viewport.normalizedX(tipX);
            virtualY = viewport.normalizedY(tipY);
        }
        applyViewport();
    }
    @Override public boolean performClick() { super.performClick(); return true; }
    void setStreamFrameRate(int fps) {
        int preferred = fps > 60 ? fps : 0;
        if (preferred == preferredFrameRate) return;
        preferredFrameRate = preferred;
        applySurfaceFrameRate(video.getHolder().getSurface());
    }
    private void applySurfaceFrameRate(Surface surface) {
        if (Build.VERSION.SDK_INT >= 30 && surface.isValid())
            surface.setFrameRate(preferredFrameRate, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT);
    }
    @Override public void surfaceCreated(SurfaceHolder holder) {
        Surface surface = holder.getSurface();
        if (preferredFrameRate != 0) applySurfaceFrameRate(surface);
        session.surface(surface);
    }
    @Override public void surfaceChanged(SurfaceHolder holder,int format,int width,int height) { }
    @Override public void surfaceDestroyed(SurfaceHolder holder) { releaseMouse(); session.surface(null); }
    @Override protected void onDetachedFromWindow() { releaseMouse(); super.onDetachedFromWindow(); }
    private final class Cursor extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path arrow = new Path();
        private final float arrowWidth = 12, arrowHeight = 15;
        Cursor(Context context) {
            super(context); setClickable(true); setContentDescription(L10n.tr("远程桌面触控区域"));
            // Match the iOS RemoteCursorArrowShape in density-independent units.
            arrow.moveTo(arrowWidth*.08f,arrowHeight*.04f);
            arrow.lineTo(arrowWidth*.08f,arrowHeight*.78f);
            arrow.lineTo(arrowWidth*.34f,arrowHeight*.60f);
            arrow.lineTo(arrowWidth*.55f,arrowHeight*.94f);
            arrow.lineTo(arrowWidth*.73f,arrowHeight*.84f);
            arrow.lineTo(arrowWidth*.52f,arrowHeight*.51f);
            arrow.lineTo(arrowWidth*.88f,arrowHeight*.49f);
            arrow.close();
        }
        // GestureDetector calls performClick only after resolving tap vs drag/long press.
        @android.annotation.SuppressLint("ClickableViewAccessibility")
        @Override public boolean onTouchEvent(MotionEvent event) { return touch(event); }
        @Override public boolean performClick() { super.performClick(); aimMouseBar(); click(1, 2); return true; }
        @Override protected void onDraw(Canvas canvas) {
            if (virtualMouse != null && !Float.isNaN(virtualX)) {
                virtualMouse.drawPointer(canvas, viewport.left() + virtualX * viewport.width(),
                    viewport.top() + virtualY * viewport.height());
                if (!showHardwareCursor) return;
            }
            int saved=canvas.save();
            canvas.translate(viewport.left()+x*viewport.width(),viewport.top()+y*viewport.height());
            float density=getResources().getDisplayMetrics().density;canvas.scale(density,density);
            // Anchor the arrow tip to the same normalized coordinate sent to the desktop.
            canvas.translate(-arrowWidth*.08f,-arrowHeight*.04f);
            paint.setStyle(Paint.Style.STROKE);paint.setStrokeWidth(1.75f);paint.setColor(Color.BLACK);canvas.drawPath(arrow,paint);
            paint.setStyle(Paint.Style.FILL);paint.setColor(Color.WHITE);canvas.drawPath(arrow,paint);
            canvas.restoreToCount(saved);
        }
    }
}
