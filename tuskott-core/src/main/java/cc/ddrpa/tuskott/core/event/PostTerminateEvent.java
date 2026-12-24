package cc.ddrpa.tuskott.core.event;

import cc.ddrpa.tuskott.core.resource.UploadResource;

public class PostTerminateEvent extends TuskottEvent {

    private final UploadResource uploadResource;

    public PostTerminateEvent(UploadResource uploadResource) {
        this.uploadResource = uploadResource;
    }

    public UploadResource getUploadResource() {
        return uploadResource;
    }
}
