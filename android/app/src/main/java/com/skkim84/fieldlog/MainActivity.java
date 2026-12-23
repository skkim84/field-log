package com.skkim84.fieldlog;

import android.app.Activity;
import android.content.ClipData;
import android.content.ContentValues;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.MediaStore;
import android.util.Log;
import android.view.KeyEvent;
import android.view.ViewGroup;
import android.webkit.ConsoleMessage;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import java.io.File;

/**
 * 현장 기록 — 안드로이드 설치형 앱.
 *
 * 앱 안의 작은 로컬 서버(http://127.0.0.1:port)가 index.html 을 내려주고,
 * 사진·영상 파일은 브라우저 저장소가 아니라 앱 전용 내부 저장소(getFilesDir()/photos)에 실제 파일로 둔다.
 * 메모·폴더 같은 텍스트는 WebView localStorage 에 두되, 같은 내용을 내부 저장소 meta.json 에도 남긴다.
 */
public class MainActivity extends Activity {

    private static final String TAG = "FieldLog";
    private static final int REQ_PICK = 1001;
    private static final int REQ_CAPTURE = 1002;

    private WebView web;
    private FileServer server;
    private ValueCallback<Uri[]> filePathCallback;
    private Uri pendingCapture;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        try {
            server = new FileServer(this);
            int port = server.start();
            buildWebView("http://127.0.0.1:" + port + "/");
        } catch (Exception e) {
            Log.e(TAG, "server start failed", e);
            Toast.makeText(this, "저장 서버를 시작하지 못했습니다: " + e.getMessage(), Toast.LENGTH_LONG).show();
            buildWebView("file:///android_asset/index.html");
        }
    }

    private void buildWebView(String url) {
        web = new WebView(this);
        WebSettings st = web.getSettings();
        st.setJavaScriptEnabled(true);
        st.setDomStorageEnabled(true);
        st.setDatabaseEnabled(true);
        st.setAllowFileAccess(true);
        st.setAllowContentAccess(true);
        st.setMediaPlaybackRequiresUserGesture(false);
        st.setLoadWithOverviewMode(true);
        st.setUseWideViewPort(true);
        st.setSupportZoom(false);
        st.setTextZoom(100);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            st.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        }
        WebView.setWebContentsDebuggingEnabled(true);

        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri u = request.getUrl();
                String s = u == null ? "" : u.toString();
                // 앱 안의 페이지(127.0.0.1)만 연다. prompt:·intent: 같은 링크로 오류 화면이 뜨지 않게 막는다.
                return !(s.startsWith("http://127.0.0.1:") || s.startsWith("http://localhost:"));
            }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> cb, FileChooserParams params) {
                return openChooser(cb, params);
            }

            @Override
            public boolean onConsoleMessage(ConsoleMessage m) {
                Log.d(TAG, "console " + m.message() + " @" + m.lineNumber());
                return true;
            }
        });
        setContentView(web, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        web.loadUrl(url);
    }

    /* ---------- 사진·영상 고르기 / 촬영 ---------- */

    private boolean openChooser(ValueCallback<Uri[]> cb, WebChromeClient.FileChooserParams params) {
        if (filePathCallback != null) {
            filePathCallback.onReceiveValue(null);
        }
        filePathCallback = cb;
        String[] accept = params.getAcceptTypes();
        boolean wantImage = false, wantVideo = false;
        if (accept != null) {
            for (String a : accept) {
                if (a == null) continue;
                String t = a.toLowerCase();
                if (t.contains("image")) wantImage = true;
                if (t.contains("video")) wantVideo = true;
            }
        }
        try {
            if (params.isCaptureEnabled() && (wantImage || wantVideo)) {
                Intent cam = wantVideo && !wantImage ? videoCaptureIntent() : photoCaptureIntent();
                startActivityForResult(cam, REQ_CAPTURE);
                return true;
            }
            Intent pick = new Intent(Intent.ACTION_GET_CONTENT);
            pick.addCategory(Intent.CATEGORY_OPENABLE);
            /* 36판: <input multiple> 이면 갤러리에서 여러 장을 한꺼번에 고를 수 있게 한다 */
            if (params.getMode() == WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE) {
                pick.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
            }
            if (wantImage && wantVideo) {
                pick.setType("*/*");
                pick.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"image/*", "video/*"});
            } else if (wantVideo) {
                pick.setType("video/*");
            } else if (wantImage) {
                pick.setType("image/*");
            } else {
                pick.setType("*/*");
            }
            startActivityForResult(Intent.createChooser(pick, "사진·영상 고르기"), REQ_PICK);
            return true;
        } catch (Exception e) {
            Log.w(TAG, "chooser", e);
            filePathCallback = null;
            cb.onReceiveValue(null);
            return false;
        }
    }

    /** 카메라로 찍은 원본은 폰 갤러리(Pictures/현장기록)에도 한 장 남는다. */
    private Intent photoCaptureIntent() {
        ContentValues v = new ContentValues();
        v.put(MediaStore.MediaColumns.DISPLAY_NAME, "현장_" + System.currentTimeMillis() + ".jpg");
        v.put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg");
        v.put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/현장기록");
        pendingCapture = getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v);
        Intent i = new Intent(MediaStore.ACTION_IMAGE_CAPTURE);
        if (pendingCapture != null) i.putExtra(MediaStore.EXTRA_OUTPUT, pendingCapture);
        return i;
    }

    private Intent videoCaptureIntent() {
        ContentValues v = new ContentValues();
        v.put(MediaStore.MediaColumns.DISPLAY_NAME, "현장_" + System.currentTimeMillis() + ".mp4");
        v.put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4");
        v.put(MediaStore.MediaColumns.RELATIVE_PATH, "Movies/현장기록");
        pendingCapture = getContentResolver().insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, v);
        Intent i = new Intent(MediaStore.ACTION_VIDEO_CAPTURE);
        i.putExtra(MediaStore.EXTRA_VIDEO_QUALITY, 1);
        if (pendingCapture != null) i.putExtra(MediaStore.EXTRA_OUTPUT, pendingCapture);
        return i;
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_PICK) {
            Uri[] result = null;
            if (resultCode == RESULT_OK && data != null) {
                /* 37판: FileChooserParams.parseResult 는 data.getData() 만 읽고 data.getClipData() 를
                   무시한다. 삼성 갤러리·포토 피커 등은 여러 장은 물론 한 장만 골라도 결과를
                   ClipData 로 돌려주므로, ClipData 를 먼저 직접 읽어 URI 배열로 만든다. */
                ClipData clip = data.getClipData();
                if (clip != null && clip.getItemCount() > 0) {
                    java.util.List<Uri> list = new java.util.ArrayList<>();
                    for (int i = 0; i < clip.getItemCount(); i++) {
                        Uri u = clip.getItemAt(i).getUri();
                        if (u != null) list.add(u);
                    }
                    if (!list.isEmpty()) result = list.toArray(new Uri[0]);
                }
                if (result == null) {
                    result = WebChromeClient.FileChooserParams.parseResult(resultCode, data);
                }
                if (result == null && data.getData() != null) {
                    result = new Uri[]{ data.getData() };
                }
            }
            if (filePathCallback != null) filePathCallback.onReceiveValue(result);
            filePathCallback = null;
            return;
        }
        if (requestCode == REQ_CAPTURE) {
            Uri out = pendingCapture;
            pendingCapture = null;
            Uri picked = null;
            if (data != null && data.getData() != null) picked = data.getData();
            Uri[] result = null;
            if (resultCode == RESULT_OK) {
                if (picked != null) {
                    // 카메라가 자기 URI 로 돌려준 경우(EXTRA_OUTPUT 을 무시한 앱)
                    result = new Uri[]{picked};
                    if (out != null && !out.equals(picked)) {
                        try { getContentResolver().delete(out, null, null); } catch (Exception ignored) { }
                    }
                } else if (out != null) {
                    result = new Uri[]{out};
                }
            } else if (out != null) {
                try { getContentResolver().delete(out, null, null); } catch (Exception ignored) { }
            }
            if (filePathCallback != null) filePathCallback.onReceiveValue(result);
            filePathCallback = null;
        }
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK && web != null) {
            final WebView w = web;
            // 열려 있는 편집·보기 창을 먼저 닫는다(웹의 window.__flBack). 다 닫혔으면 앱을 닫는다.
            w.evaluateJavascript("(window.__flBack && window.__flBack()) ? '1' : '0'", new ValueCallback<String>() {
                @Override
                public void onReceiveValue(String value) {
                    if (value == null || !value.contains("1")) {
                        if (w.canGoBack()) w.goBack(); else MainActivity.super.onBackPressed();
                    }
                }
            });
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (web != null) web.onResume();
    }

    @Override
    protected void onPause() {
        if (web != null) web.onPause();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        if (server != null) server.stop();
        if (web != null) {
            web.loadUrl("about:blank");
            web.destroy();
            web = null;
        }
        super.onDestroy();
    }
}
