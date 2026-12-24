package cc.ddrpa.tuskott.core.event;

import cc.ddrpa.tuskott.core.resource.UploadResource;

public class PostCreateEvent extends TuskottEvent {

    private final UploadResource uploadResource;

    public PostCreateEvent(UploadResource uploadResource) {
        this.uploadResource = uploadResource;
    }

    public UploadResource getUploadResource() {
        return uploadResource;
    }
}
