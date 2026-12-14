package com.apt.session;

public class SharingCodes {

    private final String editorCode;
    private final String viewerCode;

    public SharingCodes(String editorCode, String viewerCode) {
        this.editorCode = editorCode;
        this.viewerCode = viewerCode;
    }

    public String getEditorCode() {
        return editorCode;
    }

    public String getViewerCode() {
        return viewerCode;
    }
}